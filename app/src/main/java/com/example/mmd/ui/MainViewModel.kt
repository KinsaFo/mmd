package com.example.mmd.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.provider.MediaStore
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.mmd.engine.*
import com.example.mmd.math.eulerRotate
import com.example.mmd.parser.PmxParser
import com.example.mmd.parser.VmdParser
import com.example.mmd.render.GlRenderer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

@HiltViewModel
class MainViewModel @Inject constructor(
    private val store: SceneStore,
    private val engine: SceneEngine,
    private val importer: ModelImporter,
    private val pmxParser: PmxParser,
    private val pmdParser: com.example.mmd.parser.PmdParser,
    private val vmdParser: VmdParser,
    @ApplicationContext private val ctx: Context,
    val renderer: GlRenderer,
) : ViewModel() {

    val state = store.state
    private var player: MediaPlayer? = null

    init { engine.start(); startAudioSync() }

    override fun onCleared() { player?.release(); player = null; super.onCleared() }

    fun setActive(active: Boolean) = engine.setActive(active)

    // ------------------------------------------------------------ loading

    fun addModelFolder(uri: Uri) = loadModel { importer.importTree(uri) }
    fun addModelZip(uri: Uri) = loadModel { importer.importZip(uri) }

    private fun loadModel(pick: () -> java.io.File) {
        viewModelScope.launch(Dispatchers.IO) {
            store.update { it.copy(loading = true) }
            try {
                val pmx = pick()
                val model = parseModel(pmx.readBytes())
                engine.addModel(model, pmx.parentFile!!, model.info.name.ifBlank { pmx.nameWithoutExtension })
                say("Loaded ${model.info.name.ifBlank { pmx.name }}: ${model.mesh.vertexCount} verts, ${model.bones.size} bones")
            } catch (t: Throwable) {
                say("Model load failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                store.update { it.copy(loading = false) }
            }
        }
    }

    private fun parseModel(bytes: ByteArray) =
        if (bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'M'.code.toByte()) pmxParser.parse(bytes) else pmdParser.parse(bytes)

    /** Loads the bundled sample model + dance motion + camera so there is something to test on first launch. */
    fun loadSample() {
        viewModelScope.launch(Dispatchers.IO) {
            store.update { it.copy(loading = true) }
            try {
                val dir = java.io.File(ctx.filesDir, "samples").apply { mkdirs() }
                for (n in listOf("sample_model.pmx", "sample_tex.png", "sample_motion.vmd", "sample_camera.vmd"))
                    ctx.assets.open("samples/$n").use { i -> java.io.File(dir, n).outputStream().use { o -> i.copyTo(o) } }
                val model = pmxParser.parse(java.io.File(dir, "sample_model.pmx").readBytes())
                engine.addModel(model, dir, model.info.name.ifBlank { "Sample" })
                engine.loadMotion(vmdParser.parse(java.io.File(dir, "sample_motion.vmd").readBytes()), "sample_motion.vmd")
                engine.loadMotion(vmdParser.parse(java.io.File(dir, "sample_camera.vmd").readBytes()), "sample_camera.vmd")
                say("Sample loaded - press Play")
            } catch (t: Throwable) {
                say("Sample load failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                store.update { it.copy(loading = false) }
            }
        }
    }

    fun toggleOutline() = store.update { it.copy(outline = !it.outline) }
    // ------------------------------------------------------------ music

    fun loadAudio(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val mp = MediaPlayer()
                mp.setDataSource(ctx, uri)
                mp.prepare()
                player?.release(); player = mp
                say("Music loaded (${mp.duration / 1000}s)")
            } catch (t: Throwable) { say("Music load failed: ${t.message ?: t.javaClass.simpleName}") }
        }
    }

    /** Keeps the MediaPlayer in step with the timeline (30 fps frames -> milliseconds). */
    private fun startAudioSync() {
        viewModelScope.launch {
            var wasPlaying = false
            var lastFrame = 0f
            store.state.collect { s ->
                val mp = player
                if (mp != null) try {
                    val ms = (s.frame / 30f * 1000f).toInt()
                    if (s.speed != 1f || !s.playing) {
                        if (mp.isPlaying) mp.pause()
                        if (!s.playing && abs(s.frame - lastFrame) > 0.5f) mp.seekTo(ms)
                    } else if (!wasPlaying) {
                        mp.seekTo(ms); mp.start()
                    } else if (abs(ms - mp.currentPosition) > 250) {
                        mp.seekTo(ms)
                        if (!mp.isPlaying) mp.start()
                    }
                } catch (_: IllegalStateException) { }
                wasPlaying = s.playing && s.speed == 1f
                lastFrame = s.frame
            }
        }
    }

    // ------------------------------------------------------------ extra controls

    fun stepFrame(d: Int) {
        store.update { it.copy(playing = false, frame = (it.frame.toInt() + d).toFloat().coerceIn(0f, it.lastFrame.toFloat())) }
        engine.markDirty()
    }
    fun setSpeed(v: Float) = store.update { it.copy(speed = v) }
    fun toggleShadow() = store.update { it.copy(groundShadow = !it.groundShadow) }
    fun setLightYaw(v: Float) = store.update { it.copy(lightYaw = v) }
    fun setLightPitch(v: Float) = store.update { it.copy(lightPitch = v) }
    fun setFov(v: Float) = store.update { it.copy(camera = it.camera.copy(fovDeg = v)) }
    fun resetPhysics() = engine.resetPhysics()

    fun morphList(id: Int?): List<Pair<Int, String>> = if (id == null) emptyList() else engine.morphList(id)
    fun setMorph(id: Int, index: Int, w: Float) = engine.setMorph(id, index, w)
    fun clearMorphs(id: Int) = engine.clearMorphs(id)

    /** Saves the next rendered frame to Pictures/MikuMikuAndroid. */
    fun capture() {
        renderer.requestCapture { bmp ->
            viewModelScope.launch(Dispatchers.IO) {
                try { saveBitmap(bmp); say("Saved to Pictures/MikuMikuAndroid") }
                catch (t: Throwable) { say("Save failed: ${t.message ?: t.javaClass.simpleName}") }
            }
        }
    }

    private fun saveBitmap(bmp: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "MMD_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MikuMikuAndroid")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create image")
        ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun togglePhysics() { store.update { it.copy(physicsEnabled = !it.physicsEnabled) }; engine.markDirty() }

    fun loadMotion(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            store.update { it.copy(loading = true) }
            try {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot open file")
                val motion = vmdParser.parse(bytes)
                val label = uri.lastPathSegment?.substringAfterLast('/') ?: "motion"
                engine.loadMotion(motion, label)
                say("Motion loaded: ${motion.bones.size} bones, ${motion.morphs.size} morphs" +
                    (if (motion.camera != null) ", camera" else "") + ", ${motion.lastFrame} frames")
            } catch (t: Throwable) {
                say("Motion load failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                store.update { it.copy(loading = false) }
            }
        }
    }

    private fun say(msg: String) {
        store.update { it.copy(message = msg) }
        viewModelScope.launch { delay(5000); store.update { s -> if (s.message == msg) s.copy(message = null) else s } }
    }

    // ------------------------------------------------------------ timeline

    fun togglePlay() = store.update { it.copy(playing = !it.playing) }
    fun setFrame(f: Float) { store.update { it.copy(frame = f.coerceIn(0f, it.lastFrame.toFloat())) }; engine.markDirty() }
    fun toggleLoop() = store.update { it.copy(loop = !it.loop) }

    // ------------------------------------------------------------ models

    fun select(id: Int) = store.update { it.copy(selectedModelId = id) }
    fun remove(id: Int) = engine.removeModel(id)
    fun setVisible(id: Int, v: Boolean) = engine.setVisible(id, v)

    // ------------------------------------------------------------ camera

    fun toggleCameraMode() = store.update {
        if (it.cameraMode == CameraMode.FREE && it.hasCameraMotion) it.copy(cameraMode = CameraMode.MOTION)
        else it.copy(cameraMode = CameraMode.FREE)
    }.also { engine.markDirty() }

    fun resetCamera() = store.update { it.copy(camera = SceneCamera(), cameraMode = CameraMode.FREE) }

    fun orbit(dx: Float, dy: Float) = store.update { s ->
        val c = s.camera
        s.copy(cameraMode = CameraMode.FREE,
            camera = c.copy(rotY = c.rotY + dx * 0.008f, rotX = (c.rotX + dy * 0.008f).coerceIn(-1.5f, 1.5f)))
    }

    fun pan(dx: Float, dy: Float) = store.update { s ->
        val c = s.camera
        val k = abs(c.distance) * 0.0015f
        val right = floatArrayOf(1f, 0f, 0f); eulerRotate(c.rotX, c.rotY, c.rotZ, right)
        val up = floatArrayOf(0f, 1f, 0f); eulerRotate(c.rotX, c.rotY, c.rotZ, up)
        s.copy(cameraMode = CameraMode.FREE, camera = c.copy(
            tx = c.tx - right[0] * dx * k + up[0] * dy * k,
            ty = c.ty - right[1] * dx * k + up[1] * dy * k,
            tz = c.tz - right[2] * dx * k + up[2] * dy * k))
    }

    fun zoom(factor: Float) = store.update { s ->
        if (factor <= 0f) return@update s
        val d = (abs(s.camera.distance) / factor).coerceIn(3f, 400f)
        s.copy(cameraMode = CameraMode.FREE, camera = s.camera.copy(distance = -d))
    }
}
