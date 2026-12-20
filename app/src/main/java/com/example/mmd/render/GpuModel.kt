package com.example.mmd.render

import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import com.example.mmd.engine.ModelInstance
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GL resources for one model. Created and used on the GL thread only. */
class GpuModel(private val inst: ModelInstance, private val sharedToon: IntArray) {
    private val model = inst.model
    private val mesh = model.mesh
    private val vao: Int
    private val vbo = IntArray(5)
    private val ebo: Int
    private val boneTex: Int
    private val whiteTex: Int
    private val texCache = HashMap<Int, Int>()
    private val files = HashMap<String, File>()
    private val skinBuf = ByteBuffer.allocateDirect(model.bones.size.coerceAtLeast(1) * 64)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var lastMorph: FloatArray? = null
    private var boneTexAllocated = false

    init {
        inst.dir.walkTopDown().filter { it.isFile }.forEach {
            files[it.relativeTo(inst.dir).path.replace('\\', '/').lowercase()] = it
        }
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0); vao = ids[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glGenBuffers(5, vbo, 0)
        floatBuf(0, mesh.positions, 3, GLES30.GL_DYNAMIC_DRAW)
        floatBuf(1, mesh.normals, 3, GLES30.GL_STATIC_DRAW)
        floatBuf(2, mesh.uvs, 2, GLES30.GL_STATIC_DRAW)
        // bone indices (integer attribute)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[3])
        val ib = ByteBuffer.allocateDirect(mesh.boneIndices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        ib.put(mesh.boneIndices).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.boneIndices.size * 4, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribIPointer(3, 4, GLES30.GL_INT, 0, 0)
        floatBuf(4, mesh.boneWeights, 4, GLES30.GL_STATIC_DRAW)

        GLES30.glGenBuffers(1, ids, 0); ebo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ebo)
        val eb = ByteBuffer.allocateDirect(mesh.indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        eb.put(mesh.indices).position(0)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, eb, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)

        GLES30.glGenTextures(1, ids, 0); boneTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTex)
        nearestClamp()

        GLES30.glGenTextures(1, ids, 0); whiteTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, whiteTex)
        val white = ByteBuffer.allocateDirect(4).put(byteArrayOf(-1, -1, -1, -1)); white.position(0)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, white)
        nearestClamp()
    }

    private fun nearestClamp() {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun floatBuf(slot: Int, data: FloatArray, size: Int, usage: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[slot])
        val fb = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(data).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, fb, usage)
        GLES30.glEnableVertexAttribArray(slot)
        GLES30.glVertexAttribPointer(slot, size, GLES30.GL_FLOAT, false, 0, 0)
    }

    private fun texture(index: Int): Int {
        if (index < 0 || index >= model.texturePaths.size) return 0
        return texCache.getOrPut(index) {
            val rel = model.texturePaths[index].replace('\\', '/').lowercase().removePrefix("./")
            val file = files[rel] ?: files.entries.firstOrNull { it.key.substringAfterLast('/') == rel.substringAfterLast('/') }?.value
            if (file == null) 0 else try { loadTexture(file) } catch (t: Throwable) { Log.w("GpuModel", "texture $rel failed", t); 0 }
        }
    }

    private fun loadTexture(file: File): Int {
        val bmp = if (file.extension.equals("tga", true)) TgaDecoder.decode(file) else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (bounds.outWidth / sample > MAX_TEX || bounds.outHeight / sample > MAX_TEX) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return 0
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        bmp.recycle()
        return ids[0]
    }

    private var lastSkin: FloatArray? = null

    /** Uploads morph positions and skin matrices if they changed since the last call. */
    private fun prepare() {
        val morph = inst.morphPositions
        if (morph !== lastMorph && morph != null) {
            lastMorph = morph
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            val fb = ByteBuffer.allocateDirect(morph.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            fb.put(morph).position(0)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, morph.size * 4, fb)
        }
        val skin = inst.skin
        val rows = skin.size / 16
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTex)
        if (skin !== lastSkin || !boneTexAllocated) {
            lastSkin = skin
            skinBuf.clear(); skinBuf.put(skin).position(0)
            if (!boneTexAllocated) {
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA32F, 4, rows, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, skinBuf)
                boneTexAllocated = true
            } else {
                GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 4, rows, GLES30.GL_RGBA, GLES30.GL_FLOAT, skinBuf)
            }
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /** Flattened silhouette on the ground (caller sets uShadow / uShadowMat and the stencil state). */
    fun drawShadow(p: Program) {
        prepare()
        GLES30.glBindVertexArray(vao)
        GLES30.glFrontFace(GLES30.GL_CW)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUniform1i(p.u("uEdge"), 0)
        for (m in model.materials) {
            if (m.indexCount == 0 || !m.groundShadow) continue
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.indexCount, GLES30.GL_UNSIGNED_INT, m.indexOffset * 4)
        }
        GLES30.glBindVertexArray(0)
    }

    fun draw(p: Program, edgeScale: Float, outline: Boolean = true) {
        prepare()
        GLES30.glBindVertexArray(vao)
        GLES30.glFrontFace(GLES30.GL_CW)   // PMX triangles are clockwise (left-handed)

        for (m in model.materials) {
            if (m.indexCount == 0) continue
            GLES30.glUniform1i(p.u("uEdge"), 0)
            if (m.doubleSided) GLES30.glDisable(GLES30.GL_CULL_FACE) else { GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_BACK) }
            GLES30.glUniform4f(p.u("uDiffuse"), m.diffuse.x, m.diffuse.y, m.diffuse.z, m.diffuse.w)
            GLES30.glUniform3f(p.u("uAmbient"), m.ambient.x, m.ambient.y, m.ambient.z)
            val toon = if (m.sharedToon) sharedToon.getOrElse(m.toonIndex) { 0 } else texture(m.toonIndex)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (toon != 0) toon else whiteTex)
            GLES30.glUniform1i(p.u("uToonOn"), if (toon != 0) 1 else 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glUniform3f(p.u("uSpec"), m.specular.x, m.specular.y, m.specular.z)
            GLES30.glUniform1f(p.u("uSpecPow"), if (m.specular.x + m.specular.y + m.specular.z > 0.01f) m.specularPower else 0f)
            val t = texture(m.textureIndex)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (t != 0) t else whiteTex)
            GLES30.glUniform1i(p.u("uHasTex"), if (t != 0) 1 else 0)
            val s = if (m.sphereMode in 1..2) texture(m.sphereTextureIndex) else 0
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (s != 0) s else whiteTex)
            GLES30.glUniform1i(p.u("uSphMode"), if (s != 0) m.sphereMode else 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.indexCount, GLES30.GL_UNSIGNED_INT, m.indexOffset * 4)
        }

        // outline pass: back-faces pushed out along the normal
        if (!outline) { GLES30.glBindVertexArray(0); return }
        GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_FRONT)
        GLES30.glUniform1i(p.u("uEdge"), 1)
        for (m in model.materials) {
            if (m.indexCount == 0 || !m.drawEdge || m.diffuse.w < 0.99f) continue
            GLES30.glUniform4f(p.u("uEdgeColor"), m.edgeColor.x, m.edgeColor.y, m.edgeColor.z, m.edgeColor.w)
            GLES30.glUniform1f(p.u("uEdgeWidth"), m.edgeSize * edgeScale)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.indexCount, GLES30.GL_UNSIGNED_INT, m.indexOffset * 4)
        }
        GLES30.glUniform1i(p.u("uEdge"), 0)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glBindVertexArray(0)
    }

    private companion object { const val MAX_TEX = 1024 }

    fun release() {
        GLES30.glDeleteBuffers(5, vbo, 0)
        GLES30.glDeleteBuffers(1, intArrayOf(ebo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteTextures(1, intArrayOf(boneTex), 0)
        GLES30.glDeleteTextures(1, intArrayOf(whiteTex), 0)
        texCache.values.filter { it != 0 }.forEach { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
    }
}
