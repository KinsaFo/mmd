package com.example.mmd.anim

import com.example.mmd.math.Q
import com.example.mmd.model.PmxBone
import com.example.mmd.model.PmxIk
import com.example.mmd.model.PmxIkLink
import com.example.mmd.model.PmxModel
import com.example.mmd.model.PmxMorphOffset
import com.example.mmd.model.VmdMotion
import com.example.mmd.model.BoneTrack
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.sqrt

/** Static skeleton data derived from PMX bones. */
class Skeleton(bones: List<PmxBone>) {
    val n = bones.size
    val parent = IntArray(n) { val p = bones[it].parentIndex; if (p in 0 until n && p != it) p else -1 }
    val restPos = FloatArray(n * 3).also { a ->
        for (i in 0 until n) { a[i * 3] = bones[i].position.x; a[i * 3 + 1] = bones[i].position.y; a[i * 3 + 2] = bones[i].position.z }
    }
    val localRest = FloatArray(n * 3).also { a ->
        for (i in 0 until n) for (k in 0 until 3) {
            a[i * 3 + k] = restPos[i * 3 + k] - if (parent[i] >= 0) restPos[parent[i] * 3 + k] else 0f
        }
    }
    val names: List<String> = bones.map { it.name }
    val inheritRot = BooleanArray(n) {
        val b = bones[it]; b.inheritRotation && b.inheritParent in 0 until n && b.inheritParent != it
    }
    val inheritSrc = IntArray(n) { bones[it].inheritParent }
    val inheritRate = FloatArray(n) { bones[it].inheritRate }
    val ikOf: Array<PmxIk?> = Array(n) { bones[it].ik }
    val ikBones: IntArray = (0 until n).filter { bones[it].ik != null }.toIntArray()
    val ikLinks: Array<List<PmxIkLink>> = Array(n) { i -> bones[i].ik?.links?.filter { it.boneIndex in 0 until n } ?: emptyList() }

    /** Evaluation order: parents (and inherit sources) before children. */
    val order: IntArray

    init {
        val state = IntArray(n)
        val list = ArrayList<Int>(n)
        fun visit(i: Int) {
            if (state[i] != 0) return
            state[i] = 1
            if (parent[i] >= 0) visit(parent[i])
            if (inheritRot[i]) visit(inheritSrc[i])
            state[i] = 2
            list.add(i)
        }
        for (i in 0 until n) visit(i)
        order = list.toIntArray()
    }
}

/** Mutable per-instance pose: animation inputs, solved local rotations, and global position/rotation per bone. */
class Pose(val sk: Skeleton) {
    private val n = sk.n
    val animT = FloatArray(n * 3)
    val animR = FloatArray(n * 4)
    val ikR = FloatArray(n * 4)
    val localR = FloatArray(n * 4)
    val gp = FloatArray(n * 3)
    val gq = FloatArray(n * 4)
    /** Bones whose global transform was set externally (physics) and must not be recomputed. */
    val override = BooleanArray(n)
    /** Per IK bone on/off (VMD IK keys). */
    val ikEnabled = BooleanArray(n) { true }

    private var tracks: Array<BoneTrack?> = arrayOfNulls(n)
    private val t4 = FloatArray(4); private val t4b = FloatArray(4); private val t3 = FloatArray(3)
    private val ident = floatArrayOf(0f, 0f, 0f, 1f)

    init { clearAnim() }

    fun bindMotion(m: VmdMotion?) {
        tracks = Array(n) { m?.bones?.get(sk.names[it]) }
    }

    fun clearAnim() {
        animT.fill(0f); override.fill(false)
        for (i in 0 until n) { Q.identity(animR, i * 4); Q.identity(ikR, i * 4); Q.identity(localR, i * 4) }
    }

    fun sampleMotion(frame: Float) {
        for (i in 0 until n) tracks[i]?.let { Interp.sampleBone(it, frame, animT, i * 3, animR, i * 4) }
    }

    fun updateBone(i: Int) {
        Q.mul(ikR, i * 4, animR, i * 4, t4, 0)
        if (sk.inheritRot[i]) {
            Q.slerp(ident, 0, localR, sk.inheritSrc[i] * 4, sk.inheritRate[i], t4b, 0)
            Q.mul(t4b, 0, t4, 0, t4, 0)
        }
        Q.copy(t4, 0, localR, i * 4)
        val tx = sk.localRest[i * 3] + animT[i * 3]
        val ty = sk.localRest[i * 3 + 1] + animT[i * 3 + 1]
        val tz = sk.localRest[i * 3 + 2] + animT[i * 3 + 2]
        val p = sk.parent[i]
        if (p < 0) {
            gp[i * 3] = tx; gp[i * 3 + 1] = ty; gp[i * 3 + 2] = tz
            Q.copy(t4, 0, gq, i * 4)
        } else {
            Q.rotate(gq, p * 4, tx, ty, tz, t3, 0)
            gp[i * 3] = gp[p * 3] + t3[0]; gp[i * 3 + 1] = gp[p * 3 + 1] + t3[1]; gp[i * 3 + 2] = gp[p * 3 + 2] + t3[2]
            Q.mul(gq, p * 4, t4, 0, gq, i * 4)
        }
    }

    fun computeAll() {
        for (i in sk.order) if (!override[i]) updateBone(i)
    }

    // ------------------------------------------------------------ IK (CCD)

    fun solveIk() { for (b in sk.ikBones) solve(b) }

    private val ve = FloatArray(3); private val vt = FloatArray(3)
    private val cur = FloatArray(4); private val dq = FloatArray(4); private val inv = FloatArray(4)
    private val eul = FloatArray(3); private val ac = FloatArray(4)

    private fun solve(ikIdx: Int) {
        if (!ikEnabled[ikIdx]) return
        val ik = sk.ikOf[ikIdx] ?: return
        val eff = ik.targetBone
        val links = sk.ikLinks[ikIdx]
        if (eff !in 0 until n || links.isEmpty()) return
        val tx = gp[ikIdx * 3]; val ty = gp[ikIdx * 3 + 1]; val tz = gp[ikIdx * 3 + 2]
        for (iter in 0 until min(ik.loopCount, 64)) {
            val dx = gp[eff * 3] - tx; val dy = gp[eff * 3 + 1] - ty; val dz = gp[eff * 3 + 2] - tz
            if (dx * dx + dy * dy + dz * dz < 1e-8f) return
            for (link in links) {
                val lb = link.boneIndex
                Q.conj(gq, lb * 4, inv, 0)
                Q.rotate(inv, 0, gp[eff * 3] - gp[lb * 3], gp[eff * 3 + 1] - gp[lb * 3 + 1], gp[eff * 3 + 2] - gp[lb * 3 + 2], ve, 0)
                Q.rotate(inv, 0, tx - gp[lb * 3], ty - gp[lb * 3 + 1], tz - gp[lb * 3 + 2], vt, 0)
                if (!norm(ve) || !norm(vt)) continue
                val dot = (ve[0] * vt[0] + ve[1] * vt[1] + ve[2] * vt[2]).coerceIn(-1f, 1f)
                var ang = acos(dot)
                if (ang < 1e-5f) continue
                ang = min(ang, ik.limitAngle)
                var ax = ve[1] * vt[2] - ve[2] * vt[1]
                var ay = ve[2] * vt[0] - ve[0] * vt[2]
                var az = ve[0] * vt[1] - ve[1] * vt[0]
                val lim = link.hasLimit
                val xOnly = lim && link.limitMin != null && link.limitMax != null &&
                    link.limitMin.y == 0f && link.limitMax.y == 0f && link.limitMin.z == 0f && link.limitMax.z == 0f
                if (xOnly) { ax = if (ax >= 0f) 1f else -1f; ay = 0f; az = 0f }
                else {
                    val l = sqrt(ax * ax + ay * ay + az * az)
                    if (l < 1e-8f) continue
                    ax /= l; ay /= l; az /= l
                }
                Q.fromAxisAngle(ax, ay, az, ang, dq, 0)
                Q.mul(ikR, lb * 4, animR, lb * 4, cur, 0)
                Q.mul(cur, 0, dq, 0, cur, 0)
                if (lim && link.limitMin != null && link.limitMax != null) {
                    Q.toEulerYXZ(cur, 0, eul)
                    eul[0] = eul[0].coerceIn(minOf(link.limitMin.x, link.limitMax.x), maxOf(link.limitMin.x, link.limitMax.x))
                    eul[1] = eul[1].coerceIn(minOf(link.limitMin.y, link.limitMax.y), maxOf(link.limitMin.y, link.limitMax.y))
                    eul[2] = eul[2].coerceIn(minOf(link.limitMin.z, link.limitMax.z), maxOf(link.limitMin.z, link.limitMax.z))
                    Q.fromEulerYXZ(eul[0], eul[1], eul[2], cur, 0)
                }
                // ikR * animR = cur  =>  ikR = cur * conj(animR)
                Q.conj(animR, lb * 4, ac, 0)
                Q.mul(cur, 0, ac, 0, ikR, lb * 4)
                Q.normalize(ikR, lb * 4)
                for (k in links.indices.reversed()) updateBone(links[k].boneIndex)
                updateBone(eff)
            }
        }
    }

    private fun norm(v: FloatArray): Boolean {
        val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        if (l < 1e-6f) return false
        v[0] /= l; v[1] /= l; v[2] /= l
        return true
    }

    /** Column-major skinning matrices (one 4x4 per bone): global transform * inverse bind translation. */
    fun writeSkin(out: FloatArray) {
        val r = FloatArray(3)
        for (i in 0 until n) {
            val x = gq[i * 4]; val y = gq[i * 4 + 1]; val z = gq[i * 4 + 2]; val w = gq[i * 4 + 3]
            val o = i * 16
            out[o] = 1f - 2f * (y * y + z * z); out[o + 1] = 2f * (x * y + z * w); out[o + 2] = 2f * (x * z - y * w); out[o + 3] = 0f
            out[o + 4] = 2f * (x * y - z * w); out[o + 5] = 1f - 2f * (x * x + z * z); out[o + 6] = 2f * (y * z + x * w); out[o + 7] = 0f
            out[o + 8] = 2f * (x * z + y * w); out[o + 9] = 2f * (y * z - x * w); out[o + 10] = 1f - 2f * (x * x + y * y); out[o + 11] = 0f
            Q.rotate(gq, i * 4, sk.restPos[i * 3], sk.restPos[i * 3 + 1], sk.restPos[i * 3 + 2], r, 0)
            out[o + 12] = gp[i * 3] - r[0]; out[o + 13] = gp[i * 3 + 1] - r[1]; out[o + 14] = gp[i * 3 + 2] - r[2]; out[o + 15] = 1f
        }
    }
}

/** Evaluates vertex + group morphs from motion weights. Returns new positions only when weights changed. */
class MorphEvaluator(model: PmxModel) {
    private val morphs = model.morphs
    private val base = model.mesh.positions
    private val vertexCount = model.mesh.vertexCount
    private val byName = HashMap<String, Int>().also { m -> morphs.forEachIndexed { i, mo -> m.putIfAbsent(mo.name, i) } }
    val names: List<String> = morphs.map { it.name }
    /** Manual slider values; NaN = follow the motion. Written from the UI thread, read by the game loop. */
    val manual = FloatArray(morphs.size) { Float.NaN }
    private val w = FloatArray(morphs.size)
    private val prev = FloatArray(morphs.size)

    fun evaluate(motion: VmdMotion?, frame: Float): FloatArray? {
        if (morphs.isEmpty()) return null
        w.fill(0f)
        motion?.morphs?.forEach { (name, track) -> byName[name]?.let { w[it] = Interp.sampleMorph(track, frame) } }
        for (i in w.indices) if (!manual[i].isNaN()) w[i] = manual[i]
        if (w.contentEquals(prev)) return null
        w.copyInto(prev)
        val out = base.copyOf()
        for (i in w.indices) if (w[i] != 0f) apply(i, w[i], out, 0)
        return out
    }

    private fun apply(i: Int, weight: Float, out: FloatArray, depth: Int) {
        if (depth > 4) return
        for (o in morphs[i].offsets) when (o) {
            is PmxMorphOffset.Group -> if (o.morph in morphs.indices) apply(o.morph, weight * o.rate, out, depth + 1)
            is PmxMorphOffset.Vertex -> if (o.vertex in 0 until vertexCount) {
                out[o.vertex * 3] += o.offset.x * weight
                out[o.vertex * 3 + 1] += o.offset.y * weight
                out[o.vertex * 3 + 2] += o.offset.z * weight
            }
            else -> {}
        }
    }
}
