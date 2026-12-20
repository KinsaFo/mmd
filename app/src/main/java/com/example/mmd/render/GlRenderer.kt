package com.example.mmd.render

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import com.example.mmd.engine.SceneEngine
import com.example.mmd.engine.SceneStore
import com.example.mmd.math.M4
import com.example.mmd.math.eulerRotate
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

/**
 * Render thread. Reads only SceneState (camera) and the engine's immutable pose snapshots;
 * it never touches UI state and never blocks the game loop.
 */
class GlRenderer @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val ctx: android.content.Context,
    private val engine: SceneEngine,
    private val store: SceneStore,
) : GLSurfaceView.Renderer {

    private var model: Program? = null
    private var line: Program? = null
    private val gpu = HashMap<Int, GpuModel>()
    private val failed = HashSet<Int>()
    private var gridVao = 0
    private var gridCount = 0
    private val toonIds = IntArray(10)
    private var aspect = 1f

    private val proj = FloatArray(16); private val view = FloatArray(16); private val vp = FloatArray(16)
    private val v3 = FloatArray(3)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        gpu.clear(); failed.clear()                       // old context is gone
        model = Program(Shaders.MODEL_VS, Shaders.MODEL_FS)
        line = Program(Shaders.LINE_VS, Shaders.LINE_FS)
        GLES30.glClearColor(0.10f, 0.11f, 0.14f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        buildGrid()
        for (i in 0 until 10) toonIds[i] = try {
            ctx.assets.open("toon/toon%02d.bmp".format(i + 1)).use { s ->
                val bmp = android.graphics.BitmapFactory.decodeStream(s)
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
                android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                bmp.recycle(); ids[0]
            }
        } catch (t: Throwable) { Log.w("GlRenderer", "toon $i failed", t); 0 }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        aspect = width.toFloat() / height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val cam = store.state.value.camera
        val dist = if (abs(cam.distance) < 0.5f) -0.5f else cam.distance

        v3[0] = 0f; v3[1] = 0f; v3[2] = dist
        eulerRotate(cam.rotX, cam.rotY, cam.rotZ, v3)
        val ex = cam.tx + v3[0]; val ey = cam.ty + v3[1]; val ez = cam.tz + v3[2]
        v3[0] = 0f; v3[1] = 1f; v3[2] = 0f
        eulerRotate(cam.rotX, cam.rotY, cam.rotZ, v3)
        M4.lookAtLH(view, ex, ey, ez, cam.tx, cam.ty, cam.tz, v3[0], v3[1], v3[2])
        M4.perspectiveLH(proj, cam.fovDeg, aspect, 1f, 3000f)
        M4.mul(vp, proj, view)

        drawGrid()

        // sync GPU resources with the engine's model list
        val live = engine.models
        for (inst in live) {
            if (gpu.containsKey(inst.id) || inst.id in failed) continue
            try { gpu[inst.id] = GpuModel(inst, toonIds) } catch (t: Throwable) { Log.e("GlRenderer", "GPU upload failed", t); failed.add(inst.id) }
        }
        val ids = live.map { it.id }.toSet()
        gpu.keys.filter { it !in ids }.forEach { gpu.remove(it)?.release() }

        val p = model ?: return
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p.u("uVP"), 1, false, vp, 0)
        GLES30.glUniformMatrix4fv(p.u("uView"), 1, false, view, 0)
        GLES30.glUniform1i(p.u("uTex"), 0); GLES30.glUniform1i(p.u("uBones"), 1); GLES30.glUniform1i(p.u("uSph"), 2); GLES30.glUniform1i(p.u("uToon"), 3)
        GLES30.glUniform3f(p.u("uLightDir"), -0.3f, -0.6f, 0.75f)   // shines toward +Z (model front is -Z)
        GLES30.glUniform3f(p.u("uEye"), ex, ey, ez)
        val edgeScale = abs(dist) * 0.0008f
        val outline = store.state.value.outline
        for (inst in live) if (inst.visible) gpu[inst.id]?.draw(p, edgeScale, outline)
    }

    private fun buildGrid() {
        val pts = ArrayList<Float>()
        for (i in -12..12) {
            val c = i * 5f
            pts += listOf(c, 0f, -60f, c, 0f, 60f, -60f, 0f, c, 60f, 0f, c)
        }
        gridCount = pts.size / 3
        val ids = IntArray(2)
        GLES30.glGenVertexArrays(1, ids, 0); gridVao = ids[0]
        GLES30.glBindVertexArray(gridVao)
        GLES30.glGenBuffers(1, ids, 1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[1])
        val fb = ByteBuffer.allocateDirect(pts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(pts.toFloatArray()).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, pts.size * 4, fb, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun drawGrid() {
        val p = line ?: return
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p.u("uVP"), 1, false, vp, 0)
        GLES30.glUniform4f(p.u("uColor"), 0.35f, 0.38f, 0.45f, 1f)
        GLES30.glBindVertexArray(gridVao)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, gridCount)
        GLES30.glBindVertexArray(0)
    }
}
