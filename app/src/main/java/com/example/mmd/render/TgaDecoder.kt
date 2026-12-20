package com.example.mmd.render

import android.graphics.Bitmap
import java.io.File

/** Minimal TGA reader (uncompressed / RLE true-colour 24 and 32 bit) - Android's BitmapFactory has no TGA support. */
object TgaDecoder {
    fun decode(f: File): Bitmap? {
        val d = f.readBytes()
        if (d.size < 18) return null
        val idLen = d[0].toInt() and 0xFF
        val type = d[2].toInt() and 0xFF
        if (d[1].toInt() != 0 || (type != 2 && type != 10)) return null
        val w = (d[12].toInt() and 0xFF) or ((d[13].toInt() and 0xFF) shl 8)
        val h = (d[14].toInt() and 0xFF) or ((d[15].toInt() and 0xFF) shl 8)
        val bpp = d[16].toInt() and 0xFF
        val desc = d[17].toInt() and 0xFF
        if (w <= 0 || h <= 0 || (bpp != 24 && bpp != 32)) return null
        val bytes = bpp / 8
        var p = 18 + idLen
        val px = IntArray(w * h)
        var i = 0
        fun pixel(at: Int): Int {
            val b = d[at].toInt() and 0xFF; val g = d[at + 1].toInt() and 0xFF; val r = d[at + 2].toInt() and 0xFF
            val a = if (bytes == 4) d[at + 3].toInt() and 0xFF else 255
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        if (type == 2) {
            while (i < px.size && p + bytes <= d.size) { px[i++] = pixel(p); p += bytes }
        } else {
            while (i < px.size && p < d.size) {
                val hd = d[p++].toInt() and 0xFF
                val n = (hd and 0x7F) + 1
                if (hd and 0x80 != 0) {
                    if (p + bytes > d.size) break
                    val v = pixel(p); p += bytes
                    repeat(n) { if (i < px.size) px[i++] = v }
                } else repeat(n) { if (i < px.size && p + bytes <= d.size) { px[i++] = pixel(p); p += bytes } }
            }
        }
        if (desc and 0x20 == 0) {            // bottom-left origin -> flip rows
            for (y in 0 until h / 2) for (x in 0 until w) {
                val a = y * w + x; val c = (h - 1 - y) * w + x
                val t = px[a]; px[a] = px[c]; px[c] = t
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
