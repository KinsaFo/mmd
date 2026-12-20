package com.example.mmd.engine

import android.util.Log
import com.example.mmd.anim.Interp
import com.example.mmd.model.CameraTrack
import com.example.mmd.model.PmxModel
import com.example.mmd.model.VmdMotion
import kotlinx.coroutines.flow.updateAndGet
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.LockSupport
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max

/**
 * Fixed-timestep (60 Hz) game loop on its own thread. Advances the timeline, evaluates animation,
 * IK, morphs and physics for every model, and publishes immutable pose snapshots for the renderer.
 * The main thread and the GL thread never run this code.
 */
@Singleton
class SceneEngine @Inject constructor(private val store: SceneStore) {

    val models = CopyOnWriteArrayList<ModelInstance>()

    @Volatile private var cameraTrack: CameraTrack? = null
    @Volatile private var running = false
    @Volatile private var active = true
    @Volatile private var dirty = true
    private var thread: Thread? = null
    private var nextId = 1
    private var lastEval = Float.NaN
    private val camBuf = FloatArray(8)

    @Synchronized fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "mmd-game-loop").also { it.priority = Thread.NORM_PRIORITY + 1; it.start() }
    }

    fun setActive(a: Boolean) {
        active = a
        if (!a) store.update { it.copy(playing = false) }
    }

    @Synchronized fun addModel(model: PmxModel, dir: File, name: String): Int {
        val id = nextId++
        models.add(ModelInstance(id, name, model, dir))
        store.update { it.copy(selectedModelId = id) }
        publishModels()
        dirty = true
        return id
    }

    @Synchronized fun removeModel(id: Int) {
        models.removeAll { it.id == id }
        store.update { s -> s.copy(selectedModelId = if (s.selectedModelId == id) models.firstOrNull()?.id else s.selectedModelId) }
        recomputeLast(); publishModels(); dirty = true
    }

    fun setVisible(id: Int, v: Boolean) {
        models.firstOrNull { it.id == id }?.visible = v
        publishModels()
    }

    /** Applies bone/morph tracks to the selected model, and camera tracks to the scene. */
    @Synchronized fun loadMotion(motion: VmdMotion, label: String) {
        val sel = store.state.value.selectedModelId
        val target = models.firstOrNull { it.id == sel } ?: models.firstOrNull()
        if (motion.bones.isNotEmpty() || motion.morphs.isNotEmpty()) target?.setMotion(motion, label)
        motion.camera?.let { cameraTrack = it }
        recomputeLast()
        store.update {
            it.copy(
                frame = 0f, hasCameraMotion = cameraTrack != null,
                cameraMode = if (motion.camera != null) CameraMode.MOTION else it.cameraMode,
            )
        }
        publishModels(); dirty = true
    }

    fun markDirty() { dirty = true }

    fun morphList(modelId: Int): List<Pair<Int, String>> =
        models.firstOrNull { it.id == modelId }?.morphNames?.mapIndexed { i, n -> i to n } ?: emptyList()
    fun setMorph(modelId: Int, index: Int, w: Float) { models.firstOrNull { it.id == modelId }?.setMorphWeight(index, w); dirty = true }
    fun clearMorphs(modelId: Int) { models.firstOrNull { it.id == modelId }?.clearMorphWeights(); dirty = true }
    fun resetPhysics() { for (m in models) m.resetPhysics(); dirty = true }

    private fun recomputeLast() {
        var last = cameraTrack?.frames?.lastOrNull() ?: 0
        for (m in models) m.motion?.let { last = max(last, it.lastFrame) }
        store.update { it.copy(lastFrame = last) }
    }

    private fun publishModels() {
        store.update { s ->
            s.copy(models = models.map {
                ModelInfo(it.id, it.name, it.model.mesh.vertexCount, it.model.bones.size,
                    it.model.materials.size, it.visible, it.motionName)
            })
        }
    }

    // ---------------------------------------------------------------- loop

    private fun loop() {
        var last = System.nanoTime()
        var acc = 0L
        while (running) {
            if (!active) { LockSupport.parkNanos(50_000_000L); last = System.nanoTime(); continue }
            val now = System.nanoTime()
            acc += now - last; last = now
            if (acc > 5 * STEP_NS) acc = 5 * STEP_NS            // avoid spiral of death
            while (acc >= STEP_NS) {
                try { tick() } catch (t: Throwable) { Log.e("SceneEngine", "tick failed", t) }
                acc -= STEP_NS
            }
            LockSupport.parkNanos(max(1_000_000L, STEP_NS - acc))
        }
    }

    private fun advance(s: SceneState): SceneState {
        if (!s.playing || s.lastFrame <= 0) return s
        var f = s.frame + FRAMES_PER_TICK * s.speed
        var playing = true
        if (f >= s.lastFrame) {
            if (s.loop) f = 0f else { f = s.lastFrame.toFloat(); playing = false }
        }
        return s.copy(frame = f, playing = playing)
    }

    private fun tick() {
        val s = store.state.updateAndGet { advance(it) }
        val frame = s.frame
        val jumped = lastEval.isNaN() || abs(frame - lastEval) > 1.01f
        if (!s.playing && frame == lastEval && !dirty) return
        dirty = false
        val simulate = s.playing && !jumped && s.physicsEnabled && s.speed >= 0.5f
        for (m in models) m.evaluate(frame, simulate)
        val cam = cameraTrack
        if (cam != null && s.cameraMode == CameraMode.MOTION) {
            Interp.sampleCamera(cam, frame, camBuf)
            store.update {
                it.copy(camera = SceneCamera(
                    camBuf[1], camBuf[2], camBuf[3], camBuf[0],
                    -camBuf[4], camBuf[5], camBuf[6],    // MMD camera pitch is inverted relative to our convention
                    camBuf[7].coerceIn(5f, 120f),
                ))
            }
        }
        lastEval = frame
    }

    private companion object {
        const val STEP_NS = 16_666_667L
        const val FRAMES_PER_TICK = 0.5f   // 60 Hz tick, 30 fps motion
    }
}
