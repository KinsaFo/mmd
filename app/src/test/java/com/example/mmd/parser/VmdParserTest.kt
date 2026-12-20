package com.example.mmd.parser

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

class VmdParserTest {
    private val sjis = Charset.forName("Shift_JIS")

    private class W {
        val o = ByteArrayOutputStream()
        fun b(v: Int) = o.write(v)
        fun i(v: Int) { b(v); b(v shr 8); b(v shr 16); b(v shr 24) }
        fun f(v: Float) = i(v.toRawBits())
        fun raw(a: ByteArray) = o.write(a)
        fun fixed(a: ByteArray, len: Int) { o.write(a.copyOf(len)) }
    }

    private fun build(): ByteArray {
        val w = W()
        w.fixed("Vocaloid Motion Data 0002".toByteArray(), 30)
        w.fixed("model".toByteArray(), 20)
        w.i(3)                                                    // bones: two keys for センター (out of order), one other
        fun bone(name: String, frame: Int, x: Float) {
            w.fixed(name.toByteArray(sjis), 15); w.i(frame)
            w.f(x); w.f(0f); w.f(0f)
            w.f(0f); w.f(0f); w.f(0f); w.f(1f)
            w.raw(ByteArray(64) { if ((it / 4) % 4 < 2) 20 else 107 })
        }
        bone("センター", 30, 10f); bone("センター", 0, 0f); bone("右腕", 5, 1f)
        w.i(1); w.fixed("まばたき".toByteArray(sjis), 15); w.i(10); w.f(0.5f)   // morph
        w.i(1)                                                    // camera
        w.i(60); w.f(-45f); w.f(0f); w.f(10f); w.f(0f); w.f(0f); w.f(0f); w.f(0f)
        w.raw(ByteArray(24) { 20 }); w.i(30); w.b(0)
        return w.o.toByteArray()
    }

    @Test fun parsesVmd() {
        val m = VmdParser().parse(build())
        assertEquals("model", m.modelName)
        val c = m.bones["センター"]!!
        assertArrayEquals(intArrayOf(0, 30), c.frames)           // sorted
        assertEquals(0f, c.positions[0], 0f); assertEquals(10f, c.positions[3], 0f)
        assertEquals(1f, m.bones["右腕"]!!.positions[0], 0f)
        assertEquals(0.5f, m.morphs["まばたき"]!!.weights[0], 0f)
        val cam = m.camera!!
        assertEquals(-45f, cam.distances[0], 0f)
        assertEquals(10f, cam.positions[1], 0f)
        assertEquals(30, cam.fovs[0].toInt())
        assertEquals(60, m.lastFrame)
    }

    @Test fun parsesVpd() {
        val vpd = """Vocaloid Pose Data file

model.osm;		// parent
1;			// bones

Bone0{センター
  1.0,2.0,3.0;		// trans
  0.0,0.0,0.0,1.0;	// quat
}
""".toByteArray(sjis)
        val m = VmdParser().parse(vpd)
        val t = m.bones["センター"]!!
        assertEquals(3f, t.positions[2], 0f)
        assertEquals(1f, t.rotations[3], 0f)
    }

    @Test(expected = VmdParseException::class) fun rejectsGarbage() { VmdParser().parse(ByteArray(100)) }
}
