package com.example.mmd.parser

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

/** Ground truth values below were obtained by walking the real files byte-by-byte with an independent reference parser. */
class RealDataTest {
    private val samples = File("src/main/assets/samples")

    @Test fun samplePmx() {
        val m = PmxParser().parse(File(samples, "sample_model.pmx").readBytes())
        assertEquals(5714, m.mesh.vertexCount)
        assertEquals(23412, m.mesh.indices.size)
        assertEquals(7, m.materials.size)
        assertEquals(26, m.bones.size)
        assertEquals(2, m.morphs.size)
        assertEquals(4, m.rigidBodies.size)
        assertEquals(m.mesh.indices.size, m.materials.sumOf { it.indexCount })
    }

    @Test fun sampleVmdAndCamera() {
        val motion = VmdParser().parse(File(samples, "sample_motion.vmd").readBytes())
        assertEquals(16, motion.bones.size)
        assertTrue(motion.lastFrame > 0)
        val cam = VmdParser().parse(File(samples, "sample_camera.vmd").readBytes()).camera!!
        assertEquals(7, cam.frames.size)
        assertEquals(-34f, cam.distances[0], 1e-4f)
        assertEquals(30, cam.fovs[0].toInt())   // this file stores FOV as a float; the parser must cope
    }

    @Test fun ikSwitchSectionIsParsed() {
        val w = ByteArrayOutputStream()
        fun i(v: Int) { for (s in 0..24 step 8) w.write(v shr s) }
        w.write("Vocaloid Motion Data 0002".toByteArray().copyOf(30)); w.write("m".toByteArray().copyOf(20))
        i(0); i(0); i(0); i(0); i(0)                                  // bones, morphs, camera, light, shadow
        i(2)                                                          // 2 IK key frames
        val sj = Charset.forName("Shift_JIS")
        i(0); w.write(1); i(1); w.write("左足ＩＫ".toByteArray(sj).copyOf(20)); w.write(1)
        i(60); w.write(1); i(1); w.write("左足ＩＫ".toByteArray(sj).copyOf(20)); w.write(0)
        val t = VmdParser().parse(w.toByteArray()).ikSwitches["左足ＩＫ"]!!
        assertArrayEquals(intArrayOf(0, 60), t.frames)
        assertArrayEquals(booleanArrayOf(true, false), t.enabled)
    }

    /** Run with MMD_DIR=/path/to/extracted/MikuMikuDanceE_v932x64 ./gradlew test */
    @Test fun mmdShippedPmdModels() {
        val dir = System.getenv("MMD_DIR")
        assumeTrue(dir != null)
        // name -> vertices, bones, iks, rigid bodies, joints, materials
        val expect = mapOf(
            "Miku_Hatsune.pmd" to intArrayOf(9036, 122, 7, 45, 27, 17),
            "Miku_Hatsune_Ver2.pmd" to intArrayOf(12354, 140, 7, 45, 27, 17),
            "KAITO.pmd" to intArrayOf(7133, 106, 6, 0, 0, 15),
            "Luka_Megurine.pmd" to intArrayOf(20402, 188, 4, 71, 57, 31),
            "Rin_Kagamine.pmd" to intArrayOf(8786, 102, 4, 24, 13, 13).also { it[3] = -1 },  // physics counts unchecked
        )
        for ((file, e) in expect) {
            val m = PmdParser().parse(File(dir, "UserFile/Model/$file").readBytes())
            assertEquals("$file verts", e[0], m.mesh.vertexCount)
            assertEquals("$file bones", e[1], m.bones.size)
            assertEquals("$file iks", e[2], m.bones.count { it.ik != null })
            if (e[3] >= 0) { assertEquals("$file rigid", e[3], m.rigidBodies.size); assertEquals("$file joints", e[4], m.joints.size) }
            assertEquals("$file materials", e[5], m.materials.size)
            assertEquals(m.mesh.indices.size, m.materials.sumOf { it.indexCount })
            assertTrue(m.mesh.indices.all { it in 0 until m.mesh.vertexCount })
        }
        val miku = PmdParser().parse(File(dir, "UserFile/Model/Miku_Hatsune_Ver2.pmd").readBytes())
        val legIk = miku.bones.first { it.name == "左足ＩＫ" }.ik!!
        assertEquals(2.0f, legIk.limitAngle, 1e-3f)
        assertEquals(2, legIk.links.size)
        assertTrue(legIk.links[0].hasLimit)                          // knee
        assertTrue(miku.bones.any { it.inheritRotation })           // twist links / eyes
    }
}
