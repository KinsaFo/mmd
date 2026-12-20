package com.example.mmd.anim

import com.example.mmd.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class AnimTest {
    @Test fun bezierLinearAndMonotone() {
        assertEquals(0.5f, Interp.bezier(20 / 127f, 20 / 127f, 107 / 127f, 107 / 127f, 0.5f), 0.01f)
        var prev = 0f
        for (i in 1..10) { val y = Interp.bezier(0.8f, 0f, 0.2f, 1f, i / 10f); assertTrue(y >= prev); prev = y }
    }

    @Test fun boneSamplingInterpolates() {
        val linear = ByteArray(64) { if ((it / 4) % 4 < 2) 20 else 107 }
        val tr = BoneTrack("a", intArrayOf(0, 10), floatArrayOf(0f, 0f, 0f, 10f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), linear + linear)
        val t = FloatArray(3); val q = FloatArray(4)
        Interp.sampleBone(tr, 5f, t, 0, q, 0)
        assertEquals(5f, t[0], 0.1f)
        Interp.sampleBone(tr, 99f, t, 0, q, 0)
        assertEquals(10f, t[0], 0f)
    }

    private fun bone(name: String, y: Float, parent: Int, x: Float = 0f, ik: PmxIk? = null) = PmxBone(
        name, name, Vec3(x, y, 0f), parent, 0, 0x001E or (if (ik != null) 0x20 else 0), -1, Vec3(0f, 0f, 0f),
        -1, 0f, null, null, null, 0, ik,
    )

    @Test fun ikReachesTarget() {
        val ik = PmxIk(targetBone = 3, loopCount = 40, limitAngle = 1f, links = listOf(
            PmxIkLink(2, false, null, null), PmxIkLink(1, false, null, null)))
        val bones = listOf(bone("root", 0f, -1), bone("upper", 10f, 0), bone("lower", 20f, 1),
            bone("eff", 30f, 2), bone("ik", 30f, 0, ik = ik))
        val pose = Pose(Skeleton(bones))
        pose.animT[4 * 3] = 15f; pose.animT[4 * 3 + 1] = -10f     // IK target to (15, 20, 0)
        pose.computeAll(); pose.solveIk(); pose.computeAll()
        val dx = pose.gp[9] - 15f; val dy = pose.gp[10] - 20f; val dz = pose.gp[11]
        assertTrue("effector off by ${sqrt(dx * dx + dy * dy + dz * dz)}", dx * dx + dy * dy + dz * dz < 0.25f)
    }

    @Test fun restPoseSkinIsIdentity() {
        val pose = Pose(Skeleton(listOf(bone("root", 0f, -1), bone("a", 10f, 0))))
        pose.computeAll()
        val m = FloatArray(32); pose.writeSkin(m)
        for (b in 0..1) for (i in 0 until 16) assertEquals("b$b[$i]", if (i % 5 == 0) 1f else 0f, m[b * 16 + i], 1e-5f)
    }
}
