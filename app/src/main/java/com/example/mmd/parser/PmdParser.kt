package com.example.mmd.parser

import com.example.mmd.model.*
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import javax.inject.Inject

/**
 * Parses classic PMD (v1.0) models and converts them to the PMX data model, following the same
 * conversions MMD / PMX Editor apply (IK limit = weight * 4 rad, knee X-axis limits, rigid body
 * positions made absolute, "tex*sphere" material textures split, toon list mapped to shared toons).
 * Layout verified byte-for-byte against the 11 PMD models shipped with MMD 9.32.
 */
class PmdParser @Inject constructor() {

    fun parse(bytes: ByteArray): PmxModel {
        if (bytes.size < 283 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'm'.code.toByte() || bytes[2] != 'd'.code.toByte())
            throw PmxParseException("Not a PMD file")
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        try { return read(b) } catch (e: BufferUnderflowException) { throw PmxParseException("Unexpected end of PMD file", e) }
    }

    private class RawBone(val name: String, val parent: Int, val tail: Int, val type: Int, val ikParent: Int, val pos: Vec3)

    private fun read(b: ByteBuffer): PmxModel {
        b.position(3)
        val version = b.float
        val name = str(b, 20)
        val comment = str(b, 256)

        // ---- vertices (38 bytes)
        val nv = cnt(b, 38)
        val pos = FloatArray(nv * 3); val nrm = FloatArray(nv * 3); val uv = FloatArray(nv * 2)
        val bi = IntArray(nv * 4); val bw = FloatArray(nv * 4)
        val skin = ByteArray(nv) { SkinType.BDEF2 }
        val edge = FloatArray(nv)
        for (i in 0 until nv) {
            for (k in 0 until 3) pos[i * 3 + k] = b.float
            for (k in 0 until 3) nrm[i * 3 + k] = b.float
            uv[i * 2] = b.float; uv[i * 2 + 1] = b.float
            bi[i * 4] = u16(b); bi[i * 4 + 1] = u16(b)
            val w = u8(b) / 100f
            bw[i * 4] = w; bw[i * 4 + 1] = 1f - w
            edge[i] = if (u8(b) == 0) 1f else 0f
        }
        // 0xFFFF = no bone
        for (i in bi.indices) if (bi[i] == 0xFFFF) bi[i] = 0

        // ---- indices
        val ni = cnt(b, 2)
        val indices = IntArray(ni) { u16(b) }

        // ---- materials (70 bytes) -- toon names come later, so keep raw values
        class RawMat(val diffuse: Vec4, val power: Float, val spec: Vec3, val amb: Vec3, val toon: Int, val edge: Boolean, val count: Int, val tex: String)
        val nm = cnt(b, 70)
        val rawMats = List(nm) {
            val d = Vec4(b.float, b.float, b.float, b.float)
            val p = b.float
            val s = Vec3(b.float, b.float, b.float)
            val a = Vec3(b.float, b.float, b.float)
            val toon = u8(b); val e = u8(b) == 1; val c = b.int
            RawMat(d, p, s, a, toon, e, c, str(b, 20))
        }

        // ---- bones (39 bytes)
        val nb = u16(b)
        need(b, nb * 39)
        val raw = List(nb) {
            val n = str(b, 20); val par = u16(b); val tail = u16(b); val type = u8(b); val ikp = u16(b)
            RawBone(n, if (par == 0xFFFF) -1 else par, tail, type, ikp, Vec3(b.float, b.float, b.float))
        }

        // ---- IK
        val nik = u16(b)
        val iks = HashMap<Int, PmxIk>()
        repeat(nik) {
            val ikBone = u16(b); val target = u16(b); val len = u8(b); val iter = u16(b); val w = b.float
            val links = List(len) {
                val c = u16(b)
                val knee = raw.getOrNull(c)?.name?.contains("ひざ") == true
                if (knee) PmxIkLink(c, true, Vec3(-Math.PI.toFloat(), 0f, 0f), Vec3(-0.0087266f, 0f, 0f))
                else PmxIkLink(c, false, null, null)
            }
            iks[ikBone] = PmxIk(target, iter, w * 4f, links)
        }

        val bones = raw.mapIndexed { i, r ->
            var flags = 0x0002 or 0x0010
            if (r.type == 1 || r.type == 2) flags = flags or 0x0004
            if (r.type in intArrayOf(0, 1, 2, 5, 8)) flags = flags or 0x0008
            val ik = iks[i]
            if (ik != null) flags = flags or 0x0020
            var tailBone = -1
            if (r.type !in intArrayOf(5, 9) && r.tail in 1 until nb) { flags = flags or 0x0001; tailBone = r.tail }
            var inhParent = -1; var inhRate = 0f
            if (r.type == 5 && r.ikParent in 0 until nb) { inhParent = r.ikParent; inhRate = 1f; flags = flags or 0x0100 }
            if (r.type == 9 && r.tail in 0 until nb) { inhParent = r.tail; inhRate = r.ikParent / 100f; flags = flags or 0x0100 }
            var fixed: Vec3? = null
            if (r.type == 8 && r.tail in 0 until nb) {
                val t = raw[r.tail].pos
                val dx = t.x - r.pos.x; val dy = t.y - r.pos.y; val dz = t.z - r.pos.z
                val l = Math.sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
                if (l > 1e-6f) { fixed = Vec3(dx / l, dy / l, dz / l); flags = flags or 0x0400 }
            }
            PmxBone(r.name, "", r.pos, r.parent, 0, flags, tailBone, null, inhParent, inhRate, fixed, null, null, 0, ik)
        }

        // ---- morphs ("skins"); first entry (type 0) is the base vertex list
        val ns = u16(b)
        var base = IntArray(0)
        val morphs = ArrayList<PmxMorph>()
        repeat(ns) {
            val n = str(b, 20); val c = b.int; val type = u8(b)
            if (c < 0 || c.toLong() * 16 > b.remaining()) throw PmxParseException("Bad morph size")
            if (type == 0) {
                base = IntArray(c); for (k in 0 until c) { base[k] = b.int; b.position(b.position() + 12) }
            } else {
                val offs = ArrayList<PmxMorphOffset>(c)
                for (k in 0 until c) {
                    val idx = b.int; val o = Vec3(b.float, b.float, b.float)
                    if (idx in base.indices) offs.add(PmxMorphOffset.Vertex(base[idx], o))
                }
                morphs.add(PmxMorph(n, "", type, 1, offs))
            }
        }

        // ---- display lists (skipped), English block, toon names
        val nSkinDisp = u8(b); b.position(b.position() + 2 * nSkinDisp)
        val nBoneDispNames = u8(b); b.position(b.position() + 50 * nBoneDispNames)
        val nBoneDisp = b.int; b.position(b.position() + 3 * nBoneDisp.coerceAtLeast(0))
        if (b.remaining() >= 1 && u8(b) == 1) b.position(b.position() + 20 + 256 + 20 * nb + 20 * (ns - 1).coerceAtLeast(0) + 50 * nBoneDispNames)
        val toonNames = if (b.remaining() >= 1000) List(10) { str(b, 100) } else List(10) { "toon%02d.bmp".format(it + 1) }

        // ---- materials -> PMX materials
        val texPaths = ArrayList<String>()
        fun tex(p: String): Int { var i = texPaths.indexOf(p); if (i < 0) { texPaths.add(p); i = texPaths.size - 1 }; return i }
        var offset = 0
        val materials = rawMats.mapIndexed { i, m ->
            var t = -1; var s = -1; var mode = 0
            for (part in m.tex.split('*')) {
                val p = part.trim(); if (p.isEmpty()) continue
                when (p.substringAfterLast('.', "").lowercase()) {
                    "sph" -> { s = tex(p); mode = 1 }
                    "spa" -> { s = tex(p); mode = 2 }
                    else -> if (t < 0) t = tex(p)
                }
            }
            val tn = toonNames.getOrNull(m.toon)
            val shared = m.toon == 0xFF || tn == null || tn.equals("toon%02d.bmp".format(m.toon + 1), true)
            val toonIdx = if (m.toon == 0xFF) -1 else if (shared) m.toon else tex(tn!!)
            var flags = 0
            if (m.diffuse.w < 0.9999f) flags = flags or 0x01
            if (m.edge) flags = flags or 0x10
            if (m.diffuse.w >= 0.9999f) flags = flags or 0x02
            val mat = PmxMaterial("mat$i", "", m.diffuse, m.spec, m.power, m.amb, flags, Vec4(0f, 0f, 0f, 1f), 1f,
                t, s, mode, shared, toonIdx, "", offset, m.count)
            offset += m.count
            mat
        }

        // ---- physics (optional)
        val rigids = ArrayList<PmxRigidBody>()
        val joints = ArrayList<PmxJoint>()
        if (b.remaining() >= 4) {
            val nr = cnt(b, 83)
            repeat(nr) {
                val n = str(b, 20); val bone = u16(b).let { if (it == 0xFFFF) -1 else it }
                val group = u8(b); val mask = u16(b); val shape = u8(b)
                val size = Vec3(b.float, b.float, b.float)
                val rel = Vec3(b.float, b.float, b.float)
                val rot = Vec3(b.float, b.float, b.float)
                val mass = b.float; val ld = b.float; val ad = b.float; val rest = b.float; val fr = b.float
                val mode = u8(b)
                val bp = bones.getOrNull(bone)?.position
                val abs = if (bp != null) Vec3(bp.x + rel.x, bp.y + rel.y, bp.z + rel.z) else rel
                rigids.add(PmxRigidBody(n, "", bone, group, mask, shape, size, abs, rot, mass, ld, ad, rest, fr, mode))
            }
            if (b.remaining() >= 4) {
                val nj = cnt(b, 124)
                repeat(nj) {
                    val n = str(b, 20); val a = b.int; val bb = b.int
                    fun v() = Vec3(b.float, b.float, b.float)
                    joints.add(PmxJoint(n, "", 0, a, bb, v(), v(), v(), v(), v(), v(), v(), v()))
                }
            }
        }

        val mesh = PmxMesh(nv, pos, nrm, uv, FloatArray(0), bi, bw, skin, FloatArray(nv * 9), edge, indices)
        return PmxModel(
            PmxHeader(version, true, 0, 4, 4, 4, 4, 4, 4), PmxInfo(name, "", comment, ""),
            mesh, texPaths, materials, bones, morphs, emptyList(), rigids, joints,
        )
    }

    private fun need(b: ByteBuffer, n: Int) { if (n < 0 || n > b.remaining()) throw PmxParseException("Bad PMD section size") }
    private fun cnt(b: ByteBuffer, rec: Int): Int { val n = b.int; if (n < 0 || n.toLong() * rec > b.remaining()) throw PmxParseException("Bad PMD count $n"); return n }
    private fun u8(b: ByteBuffer) = b.get().toInt() and 0xFF
    private fun u16(b: ByteBuffer) = b.short.toInt() and 0xFFFF
    private fun str(b: ByteBuffer, len: Int): String {
        val a = ByteArray(len); b.get(a)
        var e = a.indexOf(0); if (e < 0) e = len
        return String(a, 0, e, SJIS)
    }

    private companion object { val SJIS: Charset = Charset.forName("Shift_JIS") }
}
