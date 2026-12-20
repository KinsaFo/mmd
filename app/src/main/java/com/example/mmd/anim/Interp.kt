package com.example.mmd.anim

import com.example.mmd.math.Q
import com.example.mmd.model.BoneTrack
import com.example.mmd.model.CameraTrack
import com.example.mmd.model.MorphTrack

/** VMD keyframe sampling with MMD's per-channel Bezier easing. */
object Interp {

    /** y of the cubic Bezier (0,0)-(x1,y1)-(x2,y2)-(1,1) at curve parameter solving bezier_x(t) = x. All in 0..1. */
    fun bezier(x1: Float, y1: Float, x2: Float, y2: Float, x: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var lo = 0f; var hi = 1f; var t = x
        repeat(16) {
            val u = 1f - t
            val xt = 3f * u * u * t * x1 + 3f * u * t * t * x2 + t * t * t
            if (xt < x) lo = t else hi = t
            t = (lo + hi) * 0.5f
        }
        val u = 1f - t
        return 3f * u * u * t * y1 + 3f * u * t * t * y2 + t * t * t
    }

    /** Index of the last key with frame <= f, or -1 if f precedes the first key. */
    fun segment(frames: IntArray, f: Float): Int {
        var lo = 0; var hi = frames.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid] <= f) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    private fun u(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) / 127f

    /** Bone interpolation table: channel c in 0..3 (X,Y,Z,Rot): x1=[c], y1=[c+4], x2=[c+8], y2=[c+12]. */
    private fun boneCurve(ip: ByteArray, key: Int, c: Int, t: Float): Float {
        val o = key * 64 + c
        return bezier(u(ip, o), u(ip, o + 4), u(ip, o + 8), u(ip, o + 12), t)
    }

    fun sampleBone(tr: BoneTrack, f: Float, outT: FloatArray, ot: Int, outQ: FloatArray, oq: Int) {
        val n = tr.frames.size
        val a = segment(tr.frames, f)
        if (a < 0 || a == n - 1) {
            val k = if (a < 0) 0 else a
            outT[ot] = tr.positions[k * 3]; outT[ot + 1] = tr.positions[k * 3 + 1]; outT[ot + 2] = tr.positions[k * 3 + 2]
            Q.copy(tr.rotations, k * 4, outQ, oq)
            return
        }
        val b = a + 1
        val r = (f - tr.frames[a]) / (tr.frames[b] - tr.frames[a]).toFloat()
        for (c in 0 until 3) {
            val w = boneCurve(tr.interp, b, c, r)
            val pa = tr.positions[a * 3 + c]; val pb = tr.positions[b * 3 + c]
            outT[ot + c] = pa + (pb - pa) * w
        }
        Q.slerp(tr.rotations, a * 4, tr.rotations, b * 4, boneCurve(tr.interp, b, 3, r), outQ, oq)
    }

    fun ikEnabled(t: com.example.mmd.model.IkTrack, f: Float): Boolean {
        val i = segment(t.frames, f)
        return if (i < 0) true else t.enabled[i]
    }

    fun sampleMorph(tr: MorphTrack, f: Float): Float {
        val n = tr.frames.size
        val a = segment(tr.frames, f)
        if (a < 0) return tr.weights[0]
        if (a == n - 1) return tr.weights[a]
        val r = (f - tr.frames[a]) / (tr.frames[a + 1] - tr.frames[a]).toFloat()
        return tr.weights[a] + (tr.weights[a + 1] - tr.weights[a]) * r
    }

    /** out = [distance, px, py, pz, rx, ry, rz, fovDeg]. Camera curve layout: per channel x1,x2,y1,y2. */
    fun sampleCamera(c: CameraTrack, f: Float, out: FloatArray) {
        val n = c.frames.size
        val a = segment(c.frames, f)
        fun key(k: Int) {
            out[0] = c.distances[k]
            for (i in 0 until 3) { out[1 + i] = c.positions[k * 3 + i]; out[4 + i] = c.rotations[k * 3 + i] }
            out[7] = c.fovs[k].toFloat()
        }
        if (a < 0) { key(0); return }
        if (a == n - 1) { key(a); return }
        val b = a + 1
        val r = (f - c.frames[a]) / (c.frames[b] - c.frames[a]).toFloat()
        fun curve(ch: Int): Float {
            val o = b * 24 + ch * 4
            return bezier(u(c.interp, o), u(c.interp, o + 2), u(c.interp, o + 1), u(c.interp, o + 3), r)
        }
        // channels: 0 X, 1 Y, 2 Z, 3 rotation, 4 distance, 5 fov
        for (i in 0 until 3) {
            val w = curve(i)
            out[1 + i] = c.positions[a * 3 + i] + (c.positions[b * 3 + i] - c.positions[a * 3 + i]) * w
        }
        val wr = curve(3)
        for (i in 0 until 3) out[4 + i] = c.rotations[a * 3 + i] + (c.rotations[b * 3 + i] - c.rotations[a * 3 + i]) * wr
        val wd = curve(4)
        out[0] = c.distances[a] + (c.distances[b] - c.distances[a]) * wd
        val wf = curve(5)
        out[7] = c.fovs[a] + (c.fovs[b] - c.fovs[a]) * wf
    }
}
