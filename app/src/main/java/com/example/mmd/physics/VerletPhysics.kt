package com.example.mmd.physics

import com.example.mmd.anim.Pose
import com.example.mmd.anim.Skeleton
import com.example.mmd.math.Q
import com.example.mmd.model.PmxJoint
import com.example.mmd.model.PmxRigidBody
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Position-based (Verlet) solver for PMX rigid bodies and joints.
 *
 *  - mode 0 bodies are kinematic: they follow their bone and act as colliders (sphere / box / capsule).
 *  - mode 1/2 bodies are point masses with radius: Verlet integration, gravity, damping, a weak pull toward
 *    the animated rest position, joint distance constraints, neighbour (cloth-like) constraints between bodies
 *    at the same chain depth, and anti-fold constraints against the grand-parent body.
 *  - Collisions honour PMX collision groups / masks: dynamic vs kinematic shapes and dynamic vs dynamic.
 *  - Results are written back as bone rotations (mode 2) or rotation + translation (mode 1).
 * Angular joint limits / springs are not simulated (the anti-fold and neighbour constraints stand in for them).
 */
class VerletPhysics(
    private val rbs: List<PmxRigidBody>,
    joints: List<PmxJoint>,
    private val sk: Skeleton,
) {
    private val n = rbs.size
    private val dynamic = BooleanArray(n) { rbs[it].mode != 0 && rbs[it].boneIndex in 0 until sk.n }
    val hasDynamic = dynamic.any { it }
    private val dyn = (0 until n).filter { dynamic[it] }.toIntArray()
    private val kin = (0 until n).filter { !dynamic[it] }.toIntArray()

    private val pos = FloatArray(n * 3)
    private val prev = FloatArray(n * 3)
    private val target = FloatArray(n * 3)
    private val rest = FloatArray(n * 3)
    private val offset = FloatArray(n * 3)
    private val invMass = FloatArray(n)
    private val keep = FloatArray(n)
    private val radius = FloatArray(n)
    private val rq = FloatArray(n * 4)
    private val worldQ = FloatArray(n * 4)
    private val group = IntArray(n) { rbs[it].group and 15 }
    private val mask = IntArray(n) { rbs[it].nonCollisionMask }
    private val partner = IntArray(n) { -1 }
    private val jointed = HashSet<Long>()

    // constraints: joints first, then neighbours, then anti-fold
    private var cA = IntArray(0)
    private var cB = IntArray(0)
    private var cLen = FloatArray(0)
    private var cStiff = FloatArray(0)
    private var cMin = BooleanArray(0)

    private val t3 = FloatArray(3)
    private val t3b = FloatArray(3)
    private val t4 = FloatArray(4)

    private fun key(a: Int, b: Int): Long = if (a < b) a.toLong() * n + b else b.toLong() * n + a
    private fun dist(a: FloatArray, i: Int, j: Int): Float {
        val dx = a[i * 3] - a[j * 3]; val dy = a[i * 3 + 1] - a[j * 3 + 1]; val dz = a[i * 3 + 2] - a[j * 3 + 2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    init {
        for (i in 0 until n) {
            val rb = rbs[i]
            rest[i * 3] = rb.position.x; rest[i * 3 + 1] = rb.position.y; rest[i * 3 + 2] = rb.position.z
            val b = rb.boneIndex
            if (b in 0 until sk.n) for (k in 0 until 3) offset[i * 3 + k] = rest[i * 3 + k] - sk.restPos[b * 3 + k]
            invMass[i] = if (dynamic[i]) 1f / rb.mass.coerceAtLeast(0.01f) else 0f
            keep[i] = 1f - rb.linearDamping.coerceIn(0f, 0.98f)
            radius[i] = (if (rb.shape == 1) min(rb.size.x, min(rb.size.y, rb.size.z)) else rb.size.x).coerceAtLeast(0.05f)
            Q.fromEulerYXZ(rb.rotation.x, rb.rotation.y, rb.rotation.z, rq, i * 4)
        }

        val a = ArrayList<Int>(); val b = ArrayList<Int>()
        val len = ArrayList<Float>(); val st = ArrayList<Float>(); val mn = ArrayList<Boolean>()
        fun add(x: Int, y: Int, l: Float, s: Float, minOnly: Boolean) {
            a.add(x); b.add(y); len.add(l); st.add(s); mn.add(minOnly)
        }

        for (j in joints) {
            var x = j.rigidA; var y = j.rigidB
            if (x !in 0 until n || y !in 0 until n || x == y) continue
            if (dynamic[x] && !dynamic[y]) { val t = x; x = y; y = t }      // make the kinematic body the parent
            add(x, y, dist(rest, x, y), 1f, false)
            jointed.add(key(x, y))
            if (partner[y] < 0) partner[y] = x
        }

        // chain depth (number of dynamic links up to a kinematic anchor)
        val depth = IntArray(n)
        for (i in dyn) {
            var d = 0; var cur = i
            while (cur >= 0 && dynamic[cur] && d < 32) { cur = partner[cur]; d++ }
            depth[i] = d
        }
        // neighbour constraints: bodies at the same depth that sit close together (skirt rings, hair clumps)
        var added = 0
        for (xi in dyn.indices) for (yi in xi + 1 until dyn.size) {
            val x = dyn[xi]; val y = dyn[yi]
            if (added > 3000 || depth[x] != depth[y] || jointed.contains(key(x, y))) continue
            val px = partner[x]; val py = partner[y]
            if (px < 0 || py < 0) continue
            val lim = 1.5f * max(dist(rest, x, px), dist(rest, y, py))
            val dd = dist(rest, x, y)
            if (dd > 1e-4f && dd < lim) { add(x, y, dd, 0.3f, false); added++ }
        }
        // anti-fold: keep a body from collapsing onto its grand-parent
        for (i in dyn) {
            val p = partner[i]; if (p < 0) continue
            val g = partner[p]; if (g < 0) continue
            add(i, g, dist(rest, i, g) * 0.7f, 0.5f, true)
        }
        cA = a.toIntArray(); cB = b.toIntArray(); cLen = len.toFloatArray(); cStiff = st.toFloatArray(); cMin = mn.toBooleanArray()
    }

    private fun canCollide(a: Int, b: Int): Boolean =
        (mask[a] shr group[b]) and 1 == 0 && (mask[b] shr group[a]) and 1 == 0

    private fun computeTargets(pose: Pose) {
        for (i in 0 until n) {
            val b = rbs[i].boneIndex
            if (b in 0 until sk.n) {
                Q.rotate(pose.gq, b * 4, offset[i * 3], offset[i * 3 + 1], offset[i * 3 + 2], t3, 0)
                target[i * 3] = pose.gp[b * 3] + t3[0]
                target[i * 3 + 1] = pose.gp[b * 3 + 1] + t3[1]
                target[i * 3 + 2] = pose.gp[b * 3 + 2] + t3[2]
                Q.mul(pose.gq, b * 4, rq, i * 4, worldQ, i * 4)
            } else {
                for (k in 0 until 3) target[i * 3 + k] = rest[i * 3 + k]
                Q.copy(rq, i * 4, worldQ, i * 4)
            }
        }
    }

    /** Snap all bodies to the animated pose and clear velocity. */
    fun reset(pose: Pose) {
        computeTargets(pose)
        target.copyInto(pos); target.copyInto(prev)
    }

    fun step(pose: Pose, dt: Float, substeps: Int = 2) {
        computeTargets(pose)
        val h = dt / substeps
        for (s in 0 until substeps) {
            integrate(h)
            repeat(4) { solveConstraints(); collide() }
            for (i in dyn) if (pos[i * 3 + 1] < 0f) pos[i * 3 + 1] = 0f
        }
    }

    private fun integrate(h: Float) {
        for (i in 0 until n) {
            val k = i * 3
            if (!dynamic[i]) {
                for (c in 0 until 3) { pos[k + c] = target[k + c]; prev[k + c] = target[k + c] }
                continue
            }
            val damp = keep[i].coerceAtLeast(0.02f).pow(h)
            val stiff = if (rbs[i].mode == 2) 0.08f else 0.03f
            var vx = (pos[k] - prev[k]) * damp
            var vy = (pos[k + 1] - prev[k + 1]) * damp
            var vz = (pos[k + 2] - prev[k + 2]) * damp
            val sp = sqrt(vx * vx + vy * vy + vz * vz)
            if (sp > MAX_STEP) { val f = MAX_STEP / sp; vx *= f; vy *= f; vz *= f }
            prev[k] = pos[k]; prev[k + 1] = pos[k + 1]; prev[k + 2] = pos[k + 2]
            pos[k] += vx; pos[k + 1] += vy + GRAVITY * h * h; pos[k + 2] += vz
            for (c in 0 until 3) pos[k + c] += (target[k + c] - pos[k + c]) * stiff
        }
    }

    private fun solveConstraints() {
        for (j in cA.indices) {
            val a = cA[j]; val b = cB[j]
            val wsum = invMass[a] + invMass[b]
            if (wsum <= 0f) continue
            val dx = pos[b * 3] - pos[a * 3]; val dy = pos[b * 3 + 1] - pos[a * 3 + 1]; val dz = pos[b * 3 + 2] - pos[a * 3 + 2]
            val len = sqrt(dx * dx + dy * dy + dz * dz)
            if (len < 1e-6f || (cMin[j] && len >= cLen[j])) continue
            val diff = (len - cLen[j]) / len * cStiff[j]
            val ka = diff * invMass[a] / wsum; val kb = diff * invMass[b] / wsum
            pos[a * 3] += dx * ka; pos[a * 3 + 1] += dy * ka; pos[a * 3 + 2] += dz * ka
            pos[b * 3] -= dx * kb; pos[b * 3 + 1] -= dy * kb; pos[b * 3 + 2] -= dz * kb
        }
    }

    private fun collide() {
        for (i in dyn) for (k in kin) if (canCollide(i, k)) pushOut(i, k)
        for (xi in dyn.indices) for (yi in xi + 1 until dyn.size) {
            val a = dyn[xi]; val b = dyn[yi]
            if (jointed.contains(key(a, b)) || !canCollide(a, b)) continue
            val dx = pos[b * 3] - pos[a * 3]; val dy = pos[b * 3 + 1] - pos[a * 3 + 1]; val dz = pos[b * 3 + 2] - pos[a * 3 + 2]
            val md = radius[a] + radius[b]
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 >= md * md || d2 < 1e-12f) continue
            val d = sqrt(d2)
            val push = (md - d) / d
            val wsum = invMass[a] + invMass[b]
            val ka = push * invMass[a] / wsum; val kb = push * invMass[b] / wsum
            pos[a * 3] -= dx * ka; pos[a * 3 + 1] -= dy * ka; pos[a * 3 + 2] -= dz * ka
            pos[b * 3] += dx * kb; pos[b * 3 + 1] += dy * kb; pos[b * 3 + 2] += dz * kb
        }
    }

    /** Pushes dynamic body i (a sphere) out of kinematic shape k. */
    private fun pushOut(i: Int, k: Int) {
        val px = pos[i * 3]; val py = pos[i * 3 + 1]; val pz = pos[i * 3 + 2]
        val cx = pos[k * 3]; val cy = pos[k * 3 + 1]; val cz = pos[k * 3 + 2]
        val r = radius[i]
        val sz = rbs[k].size
        when (rbs[k].shape) {
            0 -> sphere(i, cx, cy, cz, sz.x + r)
            2 -> {
                Q.rotate(worldQ, k * 4, 0f, 1f, 0f, t3, 0)
                val half = sz.y * 0.5f
                val t = ((px - cx) * t3[0] + (py - cy) * t3[1] + (pz - cz) * t3[2]).coerceIn(-half, half)
                sphere(i, cx + t3[0] * t, cy + t3[1] * t, cz + t3[2] * t, sz.x + r)
            }
            else -> {
                Q.conj(worldQ, k * 4, t4, 0)
                Q.rotate(t4, 0, px - cx, py - cy, pz - cz, t3, 0)
                val lx = t3[0]; val ly = t3[1]; val lz = t3[2]
                val qx = lx.coerceIn(-sz.x, sz.x); val qy = ly.coerceIn(-sz.y, sz.y); val qz = lz.coerceIn(-sz.z, sz.z)
                val dx = lx - qx; val dy = ly - qy; val dz = lz - qz
                val d2 = dx * dx + dy * dy + dz * dz
                var ox: Float; var oy: Float; var oz: Float
                if (d2 > 1e-10f) {
                    val d = sqrt(d2)
                    if (d >= r) return
                    val f = (r - d) / d
                    ox = dx * f; oy = dy * f; oz = dz * f
                } else {                                    // centre inside the box: leave through the nearest face
                    val px2 = sz.x - abs(lx); val py2 = sz.y - abs(ly); val pz2 = sz.z - abs(lz)
                    ox = 0f; oy = 0f; oz = 0f
                    if (px2 <= py2 && px2 <= pz2) ox = (if (lx >= 0f) 1f else -1f) * (px2 + r)
                    else if (py2 <= pz2) oy = (if (ly >= 0f) 1f else -1f) * (py2 + r)
                    else oz = (if (lz >= 0f) 1f else -1f) * (pz2 + r)
                }
                Q.rotate(worldQ, k * 4, ox, oy, oz, t3b, 0)
                pos[i * 3] += t3b[0]; pos[i * 3 + 1] += t3b[1]; pos[i * 3 + 2] += t3b[2]
            }
        }
    }

    private fun sphere(i: Int, cx: Float, cy: Float, cz: Float, minDist: Float) {
        var dx = pos[i * 3] - cx; var dy = pos[i * 3 + 1] - cy; var dz = pos[i * 3 + 2] - cz
        val d2 = dx * dx + dy * dy + dz * dz
        if (d2 >= minDist * minDist) return
        var d = sqrt(d2)
        if (d < 1e-6f) { dx = 0f; dy = 1f; dz = 0f; d = 1f }
        val f = (minDist - d) / d
        pos[i * 3] += dx * f; pos[i * 3 + 1] += dy * f; pos[i * 3 + 2] += dz * f
    }

    /** Converts solved body positions into bone global transforms and marks those bones as overridden. */
    fun writeBack(pose: Pose) {
        for (i in dyn) {
            val a = partner[i]
            if (a < 0) continue
            val b = rbs[i].boneIndex
            var rx = rest[i * 3] - rest[a * 3]; var ry = rest[i * 3 + 1] - rest[a * 3 + 1]; var rz = rest[i * 3 + 2] - rest[a * 3 + 2]
            var cx = pos[i * 3] - pos[a * 3]; var cy = pos[i * 3 + 1] - pos[a * 3 + 1]; var cz = pos[i * 3 + 2] - pos[a * 3 + 2]
            val rl = sqrt(rx * rx + ry * ry + rz * rz); val cl = sqrt(cx * cx + cy * cy + cz * cz)
            if (rl < 1e-4f || cl < 1e-4f) continue
            rx /= rl; ry /= rl; rz /= rl; cx /= cl; cy /= cl; cz /= cl
            Q.fromTo(rx, ry, rz, cx, cy, cz, t4, 0)
            Q.copy(t4, 0, pose.gq, b * 4)
            if (rbs[i].mode == 1) {
                Q.rotate(t4, 0, offset[i * 3], offset[i * 3 + 1], offset[i * 3 + 2], t3, 0)
                pose.gp[b * 3] = pos[i * 3] - t3[0]
                pose.gp[b * 3 + 1] = pos[i * 3 + 1] - t3[1]
                pose.gp[b * 3 + 2] = pos[i * 3 + 2] - t3[2]
            }
            pose.override[b] = true
        }
    }

    private companion object {
        const val GRAVITY = -98f   // MMD units are ~8 cm
        const val MAX_STEP = 4f    // max displacement per substep, keeps teleports from exploding the cloth
    }
}
