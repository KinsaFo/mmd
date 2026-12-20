package com.example.mmd.physics

import com.example.mmd.anim.Pose
import com.example.mmd.anim.Skeleton
import com.example.mmd.math.Q
import com.example.mmd.model.PmxJoint
import com.example.mmd.model.PmxRigidBody
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Minimal position-based (Verlet) solver for PMX rigid bodies and joints.
 *
 *  - mode 0 bodies are kinematic: they follow their bone every step.
 *  - mode 1/2 bodies are point masses with Verlet integration, gravity, damping, a weak pull toward
 *    their animated rest position, and distance constraints taken from the PMX joints.
 *    Chains of such bodies (hair, skirts, ribbons) therefore behave like Verlet ropes / cloth strips.
 *  - Results are written back as bone rotations (mode 2) or rotation + translation (mode 1).
 * Collisions: ground plane only. Angular limits and springs from joints are not simulated.
 */
class VerletPhysics(
    private val rbs: List<PmxRigidBody>,
    joints: List<PmxJoint>,
    private val sk: Skeleton,
) {
    private val n = rbs.size
    private val dynamic = BooleanArray(n) { rbs[it].mode != 0 && rbs[it].boneIndex in 0 until sk.n }
    val hasDynamic = dynamic.any { it }

    private val pos = FloatArray(n * 3)
    private val prev = FloatArray(n * 3)
    private val target = FloatArray(n * 3)
    private val rest = FloatArray(n * 3)
    private val offset = FloatArray(n * 3)    // body center relative to its bone at rest
    private val invMass = FloatArray(n)
    private val keep = FloatArray(n)          // fraction of velocity kept per second
    private val partner = IntArray(n) { -1 }
    private val jA: IntArray
    private val jB: IntArray
    private val jLen: FloatArray
    private val t3 = FloatArray(3)
    private val t4 = FloatArray(4)

    init {
        for (i in 0 until n) {
            val rb = rbs[i]
            rest[i * 3] = rb.position.x; rest[i * 3 + 1] = rb.position.y; rest[i * 3 + 2] = rb.position.z
            val b = rb.boneIndex
            if (b in 0 until sk.n) for (k in 0 until 3) offset[i * 3 + k] = rest[i * 3 + k] - sk.restPos[b * 3 + k]
            invMass[i] = if (dynamic[i]) 1f / rb.mass.coerceAtLeast(0.01f) else 0f
            keep[i] = (1f - rb.linearDamping.coerceIn(0f, 0.98f))
        }
        val valid = joints.filter { it.rigidA in 0 until n && it.rigidB in 0 until n && it.rigidA != it.rigidB }
        jA = IntArray(valid.size) { valid[it].rigidA }
        jB = IntArray(valid.size) { valid[it].rigidB }
        jLen = FloatArray(valid.size) { dist(rest, jA[it], jB[it]) }
        for (j in valid.indices) if (partner[jB[j]] < 0) partner[jB[j]] = jA[j]
    }

    private fun dist(a: FloatArray, i: Int, j: Int): Float {
        val dx = a[i * 3] - a[j * 3]; val dy = a[i * 3 + 1] - a[j * 3 + 1]; val dz = a[i * 3 + 2] - a[j * 3 + 2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun computeTargets(pose: Pose) {
        for (i in 0 until n) {
            val b = rbs[i].boneIndex
            if (b in 0 until sk.n) {
                Q.rotate(pose.gq, b * 4, offset[i * 3], offset[i * 3 + 1], offset[i * 3 + 2], t3, 0)
                target[i * 3] = pose.gp[b * 3] + t3[0]
                target[i * 3 + 1] = pose.gp[b * 3 + 1] + t3[1]
                target[i * 3 + 2] = pose.gp[b * 3 + 2] + t3[2]
            } else {
                target[i * 3] = rest[i * 3]; target[i * 3 + 1] = rest[i * 3 + 1]; target[i * 3 + 2] = rest[i * 3 + 2]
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
            for (i in 0 until n) {
                val k = i * 3
                if (!dynamic[i]) {
                    for (c in 0 until 3) { pos[k + c] = target[k + c]; prev[k + c] = target[k + c] }
                    continue
                }
                val damp = keep[i].coerceAtLeast(0.02f).pow(h)
                val stiff = if (rbs[i].mode == 2) 0.10f else 0.05f
                for (c in 0 until 3) {
                    val v = (pos[k + c] - prev[k + c]) * damp
                    prev[k + c] = pos[k + c]
                    pos[k + c] += v + (if (c == 1) GRAVITY * h * h else 0f)
                    pos[k + c] += (target[k + c] - pos[k + c]) * stiff
                }
            }
            repeat(4) {
                for (j in jA.indices) {
                    val a = jA[j]; val b = jB[j]
                    val wsum = invMass[a] + invMass[b]
                    if (wsum <= 0f) continue
                    val dx = pos[b * 3] - pos[a * 3]; val dy = pos[b * 3 + 1] - pos[a * 3 + 1]; val dz = pos[b * 3 + 2] - pos[a * 3 + 2]
                    val len = sqrt(dx * dx + dy * dy + dz * dz)
                    if (len < 1e-6f) continue
                    val diff = (len - jLen[j]) / len
                    val ka = diff * invMass[a] / wsum; val kb = diff * invMass[b] / wsum
                    pos[a * 3] += dx * ka; pos[a * 3 + 1] += dy * ka; pos[a * 3 + 2] += dz * ka
                    pos[b * 3] -= dx * kb; pos[b * 3 + 1] -= dy * kb; pos[b * 3 + 2] -= dz * kb
                }
            }
            for (i in 0 until n) if (dynamic[i] && pos[i * 3 + 1] < 0f) pos[i * 3 + 1] = 0f
        }
    }

    /** Converts solved body positions into bone global transforms and marks those bones as overridden. */
    fun writeBack(pose: Pose) {
        for (i in 0 until n) {
            if (!dynamic[i]) continue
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
        const val GRAVITY = -98f // MMD units are ~8 cm
    }
}
