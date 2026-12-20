package com.example.mmd.parser

import com.example.mmd.model.PmxMorphOffset
import com.example.mmd.model.SkinType
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class PmxParserTest {

    private class W {
        val o = ByteArrayOutputStream()
        fun b(v: Int) = o.write(v)
        fun s(v: Int) { b(v); b(v shr 8) }
        fun i(v: Int) { s(v); s(v shr 16) }
        fun f(v: Float) = i(v.toRawBits())
        fun v3(x: Float, y: Float, z: Float) { f(x); f(y); f(z) }
        fun t(str: String) { val bs = str.toByteArray(Charsets.UTF_16LE); i(bs.size); o.write(bs) }
        fun bytes(): ByteArray = o.toByteArray()
    }

    /** Minimal valid PMX 2.0: 3 verts (BDEF1/BDEF2/SDEF), 1 tri, 1 material, 2 bones (1 IK), 1 morph, 1 rigid, 1 joint. */
    private fun buildPmx(): ByteArray = W().apply {
        o.write("PMX ".toByteArray()); f(2.0f)
        b(8); repeat(1) { b(0); b(1); b(1); b(1); b(1); b(1); b(1); b(1) } // UTF16, 1 add. UV, all idx sizes = 1
        t("Test"); t("TestEn"); t("comment"); t("commentEn")

        i(3)
        fun vtxCommon(x: Float) {
            v3(x, 0f, 0f); v3(0f, 1f, 0f); f(0.5f); f(0.5f)
            f(1f); f(2f); f(3f); f(4f) // additional UV 1
        }
        vtxCommon(0f); b(0); b(0); f(1f)                          // BDEF1 -> bone 0
        vtxCommon(1f); b(1); b(0); b(1); f(0.25f); f(1f)          // BDEF2
        vtxCommon(2f); b(3); b(0); b(1); f(0.5f)                  // SDEF
        for (k in 1..9) f(k.toFloat()); f(1f)

        i(3); b(0); b(1); b(2)                                    // faces
        i(1); t("tex/a.png")                                      // textures

        i(1)                                                      // materials
        t("mat"); t("matEn")
        f(1f); f(0.5f); f(0.25f); f(1f)                           // diffuse
        v3(0f, 0f, 0f); f(5f); v3(0.1f, 0.1f, 0.1f)
        b(0x01 or 0x10)                                           // double-sided + edge
        f(0f); f(0f); f(0f); f(1f); f(1f)
        b(0); b(0xFF); b(0); b(1); b(3); t("memo"); i(3)

        i(2)                                                      // bones
        t("root"); t("rootEn"); v3(0f, 0f, 0f); b(0xFF); i(0); s(0x0001 or 0x0002 or 0x0008 or 0x0010); b(1)
        t("ik"); t("ikEn"); v3(0f, 1f, 0f); b(0); i(1); s(0x0020 or 0x0002 or 0x0008 or 0x0010)
        v3(0f, 0f, 1f)                                            // tail offset
        b(0); i(40); f(0.5f); i(1); b(0); b(1); v3(-1f, -1f, -1f); v3(1f, 1f, 1f)

        i(1); t("m"); t("mEn"); b(1); b(1); i(1); b(1); v3(0f, 0.5f, 0f) // vertex morph

        i(1); t("frame"); t("frameEn"); b(1); i(1); b(0); b(0)    // display frames

        i(1); t("rb"); t("rbEn"); b(0); b(2); s(0xFFFF); b(1)     // rigid body
        v3(1f, 1f, 1f); v3(0f, 0f, 0f); v3(0f, 0f, 0f)
        f(1f); f(0.5f); f(0.5f); f(0f); f(0.5f); b(1)

        i(1); t("j"); t("jEn"); b(0); b(0); b(0)                  // joint
        repeat(8) { v3(0f, 0f, 0f) }
    }.bytes()

    @Test fun parsesSyntheticModel() {
        val m = PmxParser().parse(buildPmx())

        assertEquals(2.0f, m.header.version, 0f)
        assertEquals("Test", m.info.name)
        assertEquals(3, m.mesh.vertexCount)
        assertArrayEquals(intArrayOf(0, 1, 2), m.mesh.indices)
        assertEquals(1f, m.mesh.positions[3], 0f)
        assertEquals(4f, m.mesh.additionalUvs[3], 0f)

        // BDEF1
        assertEquals(1f, m.mesh.boneWeights[0], 0f)
        // BDEF2: weight w and 1-w
        assertEquals(1, m.mesh.boneIndices[4 + 1])
        assertEquals(0.25f, m.mesh.boneWeights[4], 0f)
        assertEquals(0.75f, m.mesh.boneWeights[5], 0f)
        // SDEF
        assertEquals(SkinType.SDEF, m.mesh.skinTypes[2])
        assertEquals(1f, m.mesh.sdef[2 * 9], 0f)
        assertEquals(9f, m.mesh.sdef[2 * 9 + 8], 0f)

        assertEquals(listOf("tex/a.png"), m.texturePaths)
        val mat = m.materials.single()
        assertTrue(mat.doubleSided && mat.drawEdge)
        assertEquals(0, mat.textureIndex)
        assertEquals(-1, mat.sphereTextureIndex)
        assertTrue(mat.sharedToon); assertEquals(3, mat.toonIndex)
        assertEquals(3, mat.indexCount)

        assertEquals(2, m.bones.size)
        assertEquals(-1, m.bones[0].parentIndex)
        assertEquals(1, m.bones[0].tailBone)
        val ik = m.bones[1].ik!!
        assertEquals(0, ik.targetBone); assertEquals(40, ik.loopCount)
        assertTrue(ik.links.single().hasLimit)

        val off = m.morphs.single().offsets.single() as PmxMorphOffset.Vertex
        assertEquals(1, off.vertex); assertEquals(0.5f, off.offset.y, 0f)

        assertEquals(1, m.displayFrames.single().elements.size)
        assertEquals(0xFFFF, m.rigidBodies.single().nonCollisionMask)
        assertEquals(1, m.rigidBodies.single().shape)
        assertEquals(1, m.joints.size)
    }

    @Test fun rejectsGarbage() {
        assertThrows(PmxParseException::class.java) { PmxParser().parse(ByteArray(64)) }
    }

    @Test fun truncatedFileThrowsParseException() {
        val bytes = buildPmx()
        assertThrows(PmxParseException::class.java) { PmxParser().parse(bytes.copyOf(bytes.size / 2)) }
    }

    /** Optional: MMD_TEST_PMX=/path/to/model.pmx ./gradlew test */
    @Test fun parsesRealFileIfProvided() {
        val path = System.getenv("MMD_TEST_PMX")
        assumeTrue(path != null)
        val m = PmxParser().parse(File(path!!).readBytes())
        println("${m.info.name}: v=${m.mesh.vertexCount} tris=${m.mesh.indices.size / 3} " +
            "mats=${m.materials.size} bones=${m.bones.size} morphs=${m.morphs.size} " +
            "rigid=${m.rigidBodies.size} joints=${m.joints.size}")
        assertEquals(m.mesh.indices.size, m.materials.sumOf { it.indexCount })
        assertTrue(m.mesh.indices.all { it in 0 until m.mesh.vertexCount })
    }
}
