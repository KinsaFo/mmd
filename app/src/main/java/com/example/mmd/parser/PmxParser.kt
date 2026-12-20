package com.example.mmd.parser

import com.example.mmd.model.*
import java.io.InputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject

class PmxParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Parses PMX 2.0 / 2.1 files. Soft bodies (2.1) are ignored. */
class PmxParser @Inject constructor() {

    fun parse(stream: InputStream): PmxModel = parse(stream.readBytes())

    fun parse(bytes: ByteArray): PmxModel {
        if (bytes.size < 8) throw PmxParseException("File too small")
        val magic = String(bytes, 0, 4, Charsets.ISO_8859_1)
        if (magic.startsWith("Pmd")) throw PmxParseException("PMD files are not supported yet")
        if (magic != "PMX ") throw PmxParseException("Not a PMX file (magic='$magic')")

        val r = Reader(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        try {
            r.buf.position(4)
            return readModel(r)
        } catch (e: BufferUnderflowException) {
            throw PmxParseException("Unexpected end of file", e)
        }
    }

    private fun readModel(r: Reader): PmxModel {
        val header = readHeader(r)
        val info = PmxInfo(r.text(), r.text(), r.text(), r.text())
        val meshNoIdx = readVertices(r, header)
        val indices = readFaces(r, header)
        val textures = List(r.count()) { r.text() }
        val materials = readMaterials(r)
        val bones = readBones(r)
        val morphs = readMorphs(r)
        val frames = readDisplayFrames(r)
        val rigids = readRigidBodies(r)
        val joints = readJoints(r)
        return PmxModel(
            header, info, meshNoIdx.copy(indices = indices),
            textures, materials, bones, morphs, frames, rigids, joints,
        )
    }

    private fun readHeader(r: Reader): PmxHeader {
        val version = r.f32()
        val n = r.u8()
        if (n < 8) throw PmxParseException("Unsupported globals count: $n")
        val g = IntArray(n) { r.u8() }
        r.utf8 = g[0] == 1
        r.uvCount = g[1]
        r.vtxSize = g[2]; r.texSize = g[3]; r.matSize = g[4]
        r.boneSize = g[5]; r.morphSize = g[6]; r.rigidSize = g[7]
        return PmxHeader(version, r.utf8, g[1], g[2], g[3], g[4], g[5], g[6], g[7])
    }

    private fun readVertices(r: Reader, h: PmxHeader): PmxMesh {
        val n = r.count()
        val uvN = h.additionalUvCount
        val pos = FloatArray(n * 3)
        val nrm = FloatArray(n * 3)
        val uv = FloatArray(n * 2)
        val addUv = FloatArray(n * 4 * uvN)
        val bi = IntArray(n * 4)
        val bw = FloatArray(n * 4)
        val skin = ByteArray(n)
        val sdef = FloatArray(n * 9)
        val edge = FloatArray(n)

        for (i in 0 until n) {
            for (k in 0 until 3) pos[i * 3 + k] = r.f32()
            for (k in 0 until 3) nrm[i * 3 + k] = r.f32()
            uv[i * 2] = r.f32(); uv[i * 2 + 1] = r.f32()
            for (k in 0 until 4 * uvN) addUv[i * 4 * uvN + k] = r.f32()

            val type = r.u8()
            skin[i] = type.toByte()
            when (type) {
                0 -> { // BDEF1
                    bi[i * 4] = r.idx(r.boneSize); bw[i * 4] = 1f
                }
                1, 3 -> { // BDEF2, SDEF
                    bi[i * 4] = r.idx(r.boneSize)
                    bi[i * 4 + 1] = r.idx(r.boneSize)
                    val w = r.f32()
                    bw[i * 4] = w; bw[i * 4 + 1] = 1f - w
                    if (type == 3) for (k in 0 until 9) sdef[i * 9 + k] = r.f32()
                }
                2, 4 -> { // BDEF4, QDEF
                    for (k in 0 until 4) bi[i * 4 + k] = r.idx(r.boneSize)
                    for (k in 0 until 4) bw[i * 4 + k] = r.f32()
                }
                else -> throw PmxParseException("Unknown skin type $type at vertex $i")
            }
            // unused / unbound slots point at bone 0 with weight 0
            for (k in 0 until 4) if (bi[i * 4 + k] < 0) { bi[i * 4 + k] = 0; bw[i * 4 + k] = 0f }
            edge[i] = r.f32()
        }
        return PmxMesh(n, pos, nrm, uv, addUv, bi, bw, skin, sdef, edge, IntArray(0))
    }

    private fun readFaces(r: Reader, h: PmxHeader): IntArray {
        val n = r.count()
        if (n % 3 != 0) throw PmxParseException("Index count $n is not a multiple of 3")
        return IntArray(n) { r.uidx(h.vertexIndexSize) }
    }

    private fun readMaterials(r: Reader): List<PmxMaterial> {
        val n = r.count()
        var offset = 0
        return List(n) {
            val name = r.text(); val nameEn = r.text()
            val diffuse = r.vec4(); val spec = r.vec3(); val specPow = r.f32(); val amb = r.vec3()
            val flags = r.u8()
            val edgeColor = r.vec4(); val edgeSize = r.f32()
            val tex = r.idx(r.texSize); val sphere = r.idx(r.texSize); val sphereMode = r.u8()
            val shared = r.u8() == 1
            val toon = if (shared) r.u8() else r.idx(r.texSize)
            val memo = r.text()
            val count = r.i32()
            val m = PmxMaterial(
                name, nameEn, diffuse, spec, specPow, amb, flags, edgeColor, edgeSize,
                tex, sphere, sphereMode, shared, toon, memo, offset, count,
            )
            offset += count
            m
        }
    }

    private fun readBones(r: Reader): List<PmxBone> = List(r.count()) {
        val name = r.text(); val nameEn = r.text()
        val pos = r.vec3()
        val parent = r.idx(r.boneSize)
        val layer = r.i32()
        val flags = r.u16()

        var tailBone = -1
        var tailOffset: Vec3? = null
        if (flags and 0x0001 != 0) tailBone = r.idx(r.boneSize) else tailOffset = r.vec3()

        var inhParent = -1
        var inhRate = 0f
        if (flags and 0x0300 != 0) { inhParent = r.idx(r.boneSize); inhRate = r.f32() }

        val fixedAxis = if (flags and 0x0400 != 0) r.vec3() else null
        var axisX: Vec3? = null
        var axisZ: Vec3? = null
        if (flags and 0x0800 != 0) { axisX = r.vec3(); axisZ = r.vec3() }
        val extKey = if (flags and 0x2000 != 0) r.i32() else 0

        val ik = if (flags and 0x0020 != 0) {
            val target = r.idx(r.boneSize)
            val loop = r.i32()
            val limit = r.f32()
            val links = List(r.count()) {
                val b = r.idx(r.boneSize)
                val has = r.u8() == 1
                if (has) PmxIkLink(b, true, r.vec3(), r.vec3()) else PmxIkLink(b, false, null, null)
            }
            PmxIk(target, loop, limit, links)
        } else null

        PmxBone(name, nameEn, pos, parent, layer, flags, tailBone, tailOffset,
            inhParent, inhRate, fixedAxis, axisX, axisZ, extKey, ik)
    }

    private fun readMorphs(r: Reader): List<PmxMorph> = List(r.count()) {
        val name = r.text(); val nameEn = r.text()
        val panel = r.u8(); val type = r.u8()
        val offsets = List(r.count()) { readMorphOffset(r, type) }
        PmxMorph(name, nameEn, panel, type, offsets)
    }

    private fun readMorphOffset(r: Reader, type: Int): PmxMorphOffset = when (type) {
        0 -> PmxMorphOffset.Group(r.idx(r.morphSize), r.f32())
        1 -> PmxMorphOffset.Vertex(r.uidx(r.vtxSize), r.vec3())
        2 -> PmxMorphOffset.Bone(r.idx(r.boneSize), r.vec3(), r.vec4())
        3, 4, 5, 6, 7 -> PmxMorphOffset.Uv(r.uidx(r.vtxSize), r.vec4())
        8 -> PmxMorphOffset.Material(
            r.idx(r.matSize), r.u8(),
            r.vec4(), r.vec3(), r.f32(), r.vec3(),
            r.vec4(), r.f32(),
            r.vec4(), r.vec4(), r.vec4(),
        )
        9 -> PmxMorphOffset.Flip(r.idx(r.morphSize), r.f32())
        10 -> PmxMorphOffset.Impulse(r.idx(r.rigidSize), r.u8() == 1, r.vec3(), r.vec3())
        else -> throw PmxParseException("Unknown morph type $type")
    }

    private fun readDisplayFrames(r: Reader): List<PmxDisplayFrame> = List(r.count()) {
        val name = r.text(); val nameEn = r.text()
        val special = r.u8() == 1
        val elements = List(r.count()) {
            val isMorph = r.u8() == 1
            PmxDisplayFrame.Element(isMorph, r.idx(if (isMorph) r.morphSize else r.boneSize))
        }
        PmxDisplayFrame(name, nameEn, special, elements)
    }

    private fun readRigidBodies(r: Reader): List<PmxRigidBody> = List(r.count()) {
        PmxRigidBody(
            name = r.text(), nameEn = r.text(),
            boneIndex = r.idx(r.boneSize),
            group = r.u8(), nonCollisionMask = r.u16(),
            shape = r.u8(),
            size = r.vec3(), position = r.vec3(), rotation = r.vec3(),
            mass = r.f32(), linearDamping = r.f32(), angularDamping = r.f32(),
            restitution = r.f32(), friction = r.f32(),
            mode = r.u8(),
        )
    }

    private fun readJoints(r: Reader): List<PmxJoint> {
        // Files without physics may end right after display frames.
        if (r.buf.remaining() < 4) return emptyList()
        return List(r.count()) {
            PmxJoint(
                name = r.text(), nameEn = r.text(),
                type = r.u8(),
                rigidA = r.idx(r.rigidSize), rigidB = r.idx(r.rigidSize),
                position = r.vec3(), rotation = r.vec3(),
                posLimitMin = r.vec3(), posLimitMax = r.vec3(),
                rotLimitMin = r.vec3(), rotLimitMax = r.vec3(),
                springPos = r.vec3(), springRot = r.vec3(),
            )
        }
    }

    private class Reader(val buf: ByteBuffer) {
        var utf8 = false
        var uvCount = 0
        var vtxSize = 1; var texSize = 1; var matSize = 1
        var boneSize = 1; var morphSize = 1; var rigidSize = 1

        fun u8() = buf.get().toInt() and 0xFF
        fun u16() = buf.short.toInt() and 0xFFFF
        fun i32() = buf.int
        fun f32() = buf.float
        fun vec3() = Vec3(f32(), f32(), f32())
        fun vec4() = Vec4(f32(), f32(), f32(), f32())

        /** Element count with sanity check (every element is at least 1 byte). */
        fun count(): Int {
            if (buf.remaining() < 4) return 0 // tolerate truncated optional trailing sections
            val n = buf.int
            if (n < 0 || n > buf.remaining()) throw PmxParseException("Bad element count $n")
            return n
        }

        fun text(): String {
            val n = buf.int
            if (n < 0 || n > buf.remaining()) throw PmxParseException("Bad string length $n")
            val b = ByteArray(n)
            buf.get(b)
            return String(b, if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)
        }

        /** Signed index; -1 means "none". */
        fun idx(size: Int): Int = when (size) {
            1 -> buf.get().toInt()
            2 -> buf.short.toInt()
            4 -> buf.int
            else -> throw PmxParseException("Bad index size $size")
        }

        /** Unsigned index (vertex indices). */
        fun uidx(size: Int): Int = when (size) {
            1 -> u8()
            2 -> u16()
            4 -> buf.int
            else -> throw PmxParseException("Bad index size $size")
        }
    }
}
