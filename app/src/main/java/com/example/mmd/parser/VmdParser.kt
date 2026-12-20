package com.example.mmd.parser

import com.example.mmd.model.*
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min

class VmdParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Parses VMD (motion + camera) and VPD (pose, text) files. Light/shadow/IK-switch sections are ignored. */
class VmdParser @Inject constructor() {

    fun parse(bytes: ByteArray): VmdMotion {
        val head = String(bytes, 0, min(30, bytes.size), Charsets.ISO_8859_1)
        return when {
            head.startsWith("Vocaloid Motion Data") -> parseVmd(bytes)
            head.startsWith("Vocaloid Pose Data") -> parseVpd(bytes)
            else -> throw VmdParseException("Not a VMD/VPD file")
        }
    }

    // ---------------------------------------------------------------- VMD

    fun parseVmd(bytes: ByteArray): VmdMotion {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        try {
            val head = String(bytes, 0, min(30, bytes.size), Charsets.ISO_8859_1)
            val nameLen = if (head.contains("0002")) 20 else 10
            b.position(30)
            val modelName = readName(b, nameLen)
            var last = 0

            // --- bones: 111 bytes each
            val bc = safeCount(b, 111)
            val bNames = Array(bc) { "" }
            val bFrames = IntArray(bc)
            val bPos = FloatArray(bc * 3)
            val bRot = FloatArray(bc * 4)
            val bInterp = ByteArray(bc * 64)
            for (i in 0 until bc) {
                bNames[i] = readName(b, 15)
                bFrames[i] = b.int
                for (k in 0 until 3) bPos[i * 3 + k] = b.float
                for (k in 0 until 4) bRot[i * 4 + k] = b.float
                b.get(bInterp, i * 64, 64)
            }
            val boneGroups = LinkedHashMap<String, MutableList<Int>>()
            for (i in 0 until bc) boneGroups.getOrPut(bNames[i]) { mutableListOf() }.add(i)
            val bones = LinkedHashMap<String, BoneTrack>()
            for ((name, idxs) in boneGroups) {
                idxs.sortBy { bFrames[it] }
                val n = idxs.size
                val fr = IntArray(n) { bFrames[idxs[it]] }
                val p = FloatArray(n * 3); val r = FloatArray(n * 4); val ip = ByteArray(n * 64)
                for ((j, src) in idxs.withIndex()) {
                    System.arraycopy(bPos, src * 3, p, j * 3, 3)
                    System.arraycopy(bRot, src * 4, r, j * 4, 4)
                    System.arraycopy(bInterp, src * 64, ip, j * 64, 64)
                }
                last = max(last, fr.last())
                bones[name] = BoneTrack(name, fr, p, r, ip)
            }

            // --- morphs: 23 bytes each
            val mc = safeCount(b, 23)
            val mNames = Array(mc) { "" }
            val mFrames = IntArray(mc)
            val mW = FloatArray(mc)
            for (i in 0 until mc) { mNames[i] = readName(b, 15); mFrames[i] = b.int; mW[i] = b.float }
            val morphGroups = LinkedHashMap<String, MutableList<Int>>()
            for (i in 0 until mc) morphGroups.getOrPut(mNames[i]) { mutableListOf() }.add(i)
            val morphs = LinkedHashMap<String, MorphTrack>()
            for ((name, idxs) in morphGroups) {
                idxs.sortBy { mFrames[it] }
                val fr = IntArray(idxs.size) { mFrames[idxs[it]] }
                last = max(last, fr.last())
                morphs[name] = MorphTrack(name, fr, FloatArray(idxs.size) { mW[idxs[it]] })
            }

            // --- camera: 61 bytes each (section may be absent)
            var camera: CameraTrack? = null
            if (b.remaining() >= 4) {
                val cc = safeCount(b, 61)
                if (cc > 0) {
                    val fr = IntArray(cc); val dist = FloatArray(cc)
                    val pos = FloatArray(cc * 3); val rot = FloatArray(cc * 3)
                    val ip = ByteArray(cc * 24); val fov = ShortArray(cc); val persp = BooleanArray(cc)
                    for (i in 0 until cc) {
                        fr[i] = b.int; dist[i] = b.float
                        for (k in 0 until 3) pos[i * 3 + k] = b.float
                        for (k in 0 until 3) rot[i * 3 + k] = b.float
                        b.get(ip, i * 24, 24)
                        val rawFov = b.int
                        fov[i] = (if (rawFov in 1..360) rawFov else Float.fromBits(rawFov).toInt()).toShort() // some tools write FOV as float
                        persp[i] = b.get().toInt() == 0 // 0 = perspective on
                    }
                    val order = (0 until cc).sortedBy { fr[it] }
                    camera = CameraTrack(
                        IntArray(cc) { fr[order[it]] },
                        FloatArray(cc) { dist[order[it]] },
                        FloatArray(cc * 3) { pos[order[it / 3] * 3 + it % 3] },
                        FloatArray(cc * 3) { rot[order[it / 3] * 3 + it % 3] },
                        ByteArray(cc * 24) { ip[order[it / 24] * 24 + it % 24] },
                        ShortArray(cc) { fov[order[it]] },
                        BooleanArray(cc) { persp[order[it]] },
                    )
                    last = max(last, camera.frames.last())
                }
            }
            // --- light (28 B), shadow (9 B), IK on/off keys; all optional / possibly truncated
            val ik = LinkedHashMap<String, IkTrack>()
            try {
                if (b.remaining() >= 4) { val n = b.int; if (n < 0 || n.toLong() * 28 > b.remaining()) throw BufferUnderflowException(); b.position(b.position() + n * 28) }
                if (b.remaining() >= 4) { val n = b.int; if (n < 0 || n.toLong() * 9 > b.remaining()) throw BufferUnderflowException(); b.position(b.position() + n * 9) }
                if (b.remaining() >= 4) {
                    val kc = b.int
                    val fr = LinkedHashMap<String, MutableList<Pair<Int, Boolean>>>()
                    for (k in 0 until kc) {
                        if (b.remaining() < 9) break
                        val frame = b.int; b.get(); val ic = b.int
                        if (ic < 0 || ic.toLong() * 21 > b.remaining()) break
                        for (j in 0 until ic) fr.getOrPut(readName(b, 20)) { mutableListOf() }.add(frame to (b.get().toInt() != 0))
                    }
                    for ((nm, list) in fr) {
                        list.sortBy { it.first }
                        ik[nm] = IkTrack(nm, IntArray(list.size) { list[it].first }, BooleanArray(list.size) { list[it].second })
                    }
                }
            } catch (_: BufferUnderflowException) { /* ignore a malformed tail */ }
            return VmdMotion(modelName, bones, morphs, camera, last, ik)
        } catch (e: BufferUnderflowException) {
            throw VmdParseException("Unexpected end of VMD file", e)
        }
    }

    private fun safeCount(b: ByteBuffer, recordSize: Int): Int {
        val n = b.int
        if (n < 0 || n.toLong() * recordSize > b.remaining()) throw VmdParseException("Bad record count $n")
        return n
    }

    private fun readName(b: ByteBuffer, len: Int): String {
        val raw = ByteArray(len)
        b.get(raw)
        var end = raw.indexOf(0)
        if (end < 0) end = len
        return String(raw, 0, end, SJIS)
    }

    // ---------------------------------------------------------------- VPD

    fun parseVpd(bytes: ByteArray): VmdMotion {
        val lines = String(bytes, SJIS).lines()
        val boneRe = Regex("""^\s*Bone\d+\s*\{(.*)$""")
        val morphRe = Regex("""^\s*Morph\d+\s*\{(.*)$""")
        // linear interpolation: x1=y1=20, x2=y2=107, laid out as [x1 x4][y1 x4][x2 x4][y2 x4] repeated
        val defInterp = ByteArray(64) { if ((it / 4) % 4 < 2) 20 else 107 }
        val bones = LinkedHashMap<String, BoneTrack>()
        val morphs = LinkedHashMap<String, MorphTrack>()
        var i = 0
        while (i < lines.size) {
            val bm = boneRe.find(lines[i])
            val mm = if (bm == null) morphRe.find(lines[i]) else null
            if (bm != null && i + 2 < lines.size) {
                val name = bm.groupValues[1].substringBefore("//").trim()
                val t = nums(lines[i + 1]); val q = nums(lines[i + 2])
                if (t.size >= 3 && q.size >= 4) {
                    bones[name] = BoneTrack(name, intArrayOf(0), floatArrayOf(t[0], t[1], t[2]),
                        floatArrayOf(q[0], q[1], q[2], q[3]), defInterp.copyOf())
                }
                i += 3
            } else if (mm != null && i + 1 < lines.size) {
                val name = mm.groupValues[1].substringBefore("//").trim()
                val w = nums(lines[i + 1])
                if (w.isNotEmpty()) morphs[name] = MorphTrack(name, intArrayOf(0), floatArrayOf(w[0]))
                i += 2
            } else i++
        }
        if (bones.isEmpty() && morphs.isEmpty()) throw VmdParseException("VPD contains no poses")
        return VmdMotion("", bones, morphs, null, 0)
    }

    private fun nums(line: String): List<Float> =
        line.substringBefore("//").substringBefore(";").split(",")
            .mapNotNull { it.trim().toFloatOrNull() }

    private companion object {
        val SJIS: Charset = Charset.forName("Shift_JIS")
    }
}
