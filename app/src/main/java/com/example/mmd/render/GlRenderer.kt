package com.example.mmd.render

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import com.example.mmd.engine.SceneEngine
import com.example.mmd.engine.SceneStore
import com.example.mmd.math.M4
import com.example.mmd.math.eulerRotate
import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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
    private var surfW = 1
    private var surfH = 1
    private val shadowMat = FloatArray(16)
    @Volatile private var captureCb: ((Bitmap) -> Unit)? = null

    /** The next rendered frame is read back and handed to cb (on the GL thread). */
    fun requestCapture(cb: (Bitmap) -> Unit) { captureCb = cb }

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
        surfW = width; surfH = height
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT or GLES30.GL_STENCIL_BUFFER_BIT)
        val st = store.state.value
        val cam = st.camera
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
        val cp = cos(st.lightPitch)
        val lx = sin(st.lightYaw) * cp; val ly = sin(st.lightPitch).coerceAtMost(-0.05f); val lz = cos(st.lightYaw) * cp
        GLES30.glUniform3f(p.u("uLightDir"), lx, ly, lz)   // direction the light travels (model front is -Z)
        GLES30.glUniform3f(p.u("uEye"), ex, ey, ez)
        val edgeScale = abs(dist) * 0.0008f
        val outline = st.outline

        if (st.groundShadow) {
            // planar projection onto y = 0 along the light; stencil keeps overlapping parts from darkening twice
            java.util.Arrays.fill(shadowMat, 0f)
            shadowMat[0] = 1f; shadowMat[10] = 1f; shadowMat[15] = 1f
            shadowMat[4] = -lx / ly; shadowMat[6] = -lz / ly; shadowMat[5] = 0f; shadowMat[13] = 0.03f
            GLES30.glEnable(GLES30.GL_STENCIL_TEST)
            GLES30.glStencilFunc(GLES30.GL_EQUAL, 0, 0xFF)
            GLES30.glStencilOp(GLES30.GL_KEEP, GLES30.GL_KEEP, GLES30.GL_INCR)
            GLES30.glUniform1i(p.u("uShadow"), 1)
            GLES30.glUniformMatrix4fv(p.u("uShadowMat"), 1, false, shadowMat, 0)
            for (inst in live) if (inst.visible) gpu[inst.id]?.drawShadow(p)
            GLES30.glUniform1i(p.u("uShadow"), 0)
            GLES30.glDisable(GLES30.GL_STENCIL_TEST)
        }

        for (inst in live) if (inst.visible) gpu[inst.id]?.draw(p, edgeScale, outline)

        captureCb?.let { cb -> captureCb = null; cb(readFrame()) }
    }

    private fun readFrame(): Bitmap {
        val w = surfW; val h = surfH
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val px = IntArray(w * h)
        for (y in 0 until h) {
            val row = (h - 1 - y) * w            // GL rows are bottom-up
            for (x in 0 until w) {
                val r = buf.get().toInt() and 0xFF; val g = buf.get().toInt() and 0xFF
                val b = buf.get().toInt() and 0xFF; buf.get()
                px[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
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
