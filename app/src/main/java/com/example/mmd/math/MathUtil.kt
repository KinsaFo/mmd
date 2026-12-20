package com.example.mmd.math

import kotlin.math.*

/** Quaternion helpers on FloatArray slices (x, y, z, w). All functions tolerate out aliasing an input. */
object Q {
    fun identity(a: FloatArray, o: Int) { a[o] = 0f; a[o + 1] = 0f; a[o + 2] = 0f; a[o + 3] = 1f }

    fun copy(s: FloatArray, so: Int, d: FloatArray, dO: Int) {
        val x = s[so]; val y = s[so + 1]; val z = s[so + 2]; val w = s[so + 3]
        d[dO] = x; d[dO + 1] = y; d[dO + 2] = z; d[dO + 3] = w
    }

    fun mul(a: FloatArray, ao: Int, b: FloatArray, bo: Int, out: FloatArray, oo: Int) {
        val ax = a[ao]; val ay = a[ao + 1]; val az = a[ao + 2]; val aw = a[ao + 3]
        val bx = b[bo]; val by = b[bo + 1]; val bz = b[bo + 2]; val bw = b[bo + 3]
        out[oo] = aw * bx + ax * bw + ay * bz - az * by
        out[oo + 1] = aw * by - ax * bz + ay * bw + az * bx
        out[oo + 2] = aw * bz + ax * by - ay * bx + az * bw
        out[oo + 3] = aw * bw - ax * bx - ay * by - az * bz
    }

    fun conj(a: FloatArray, ao: Int, out: FloatArray, oo: Int) {
        val x = a[ao]; val y = a[ao + 1]; val z = a[ao + 2]; val w = a[ao + 3]
        out[oo] = -x; out[oo + 1] = -y; out[oo + 2] = -z; out[oo + 3] = w
    }

    fun normalize(a: FloatArray, o: Int) {
        val l = sqrt(a[o] * a[o] + a[o + 1] * a[o + 1] + a[o + 2] * a[o + 2] + a[o + 3] * a[o + 3])
        if (l < 1e-9f) { identity(a, o); return }
        a[o] /= l; a[o + 1] /= l; a[o + 2] /= l; a[o + 3] /= l
    }

    fun rotate(q: FloatArray, qo: Int, x: Float, y: Float, z: Float, out: FloatArray, oo: Int) {
        val qx = q[qo]; val qy = q[qo + 1]; val qz = q[qo + 2]; val qw = q[qo + 3]
        val tx = 2f * (qy * z - qz * y)
        val ty = 2f * (qz * x - qx * z)
        val tz = 2f * (qx * y - qy * x)
        out[oo] = x + qw * tx + (qy * tz - qz * ty)
        out[oo + 1] = y + qw * ty + (qz * tx - qx * tz)
        out[oo + 2] = z + qw * tz + (qx * ty - qy * tx)
    }

    /** Spherical interpolation along the shortest arc. t may be outside 0..1 (used for negative inherit rates). */
    fun slerp(a: FloatArray, ao: Int, b: FloatArray, bo: Int, t: Float, out: FloatArray, oo: Int) {
        val ax = a[ao]; val ay = a[ao + 1]; val az = a[ao + 2]; val aw = a[ao + 3]
        var bx = b[bo]; var by = b[bo + 1]; var bz = b[bo + 2]; var bw = b[bo + 3]
        var cos = ax * bx + ay * by + az * bz + aw * bw
        if (cos < 0f) { cos = -cos; bx = -bx; by = -by; bz = -bz; bw = -bw }
        val k0: Float; val k1: Float
        if (cos > 0.9995f) { k0 = 1f - t; k1 = t } else {
            val th = acos(cos); val s = sin(th)
            k0 = sin((1f - t) * th) / s; k1 = sin(t * th) / s
        }
        out[oo] = k0 * ax + k1 * bx; out[oo + 1] = k0 * ay + k1 * by
        out[oo + 2] = k0 * az + k1 * bz; out[oo + 3] = k0 * aw + k1 * bw
        normalize(out, oo)
    }

    /** Axis must be unit length. */
    fun fromAxisAngle(x: Float, y: Float, z: Float, angle: Float, out: FloatArray, oo: Int) {
        val s = sin(angle * 0.5f)
        out[oo] = x * s; out[oo + 1] = y * s; out[oo + 2] = z * s; out[oo + 3] = cos(angle * 0.5f)
    }

    /** Shortest rotation taking unit vector a onto unit vector b. */
    fun fromTo(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, out: FloatArray, oo: Int) {
        val d = ax * bx + ay * by + az * bz
        if (d > 0.999999f) { identity(out, oo); return }
        if (d < -0.999999f) {
            var px: Float; var py: Float; var pz: Float
            if (abs(ax) < 0.9f) { px = 0f; py = az; pz = -ay } else { px = -az; py = 0f; pz = ax }
            val l = sqrt(px * px + py * py + pz * pz)
            out[oo] = px / l; out[oo + 1] = py / l; out[oo + 2] = pz / l; out[oo + 3] = 0f
            return
        }
        out[oo] = ay * bz - az * by; out[oo + 1] = az * bx - ax * bz; out[oo + 2] = ax * by - ay * bx
        out[oo + 3] = 1f + d
        normalize(out, oo)
    }

    /** MMD Euler order: R = Ry * Rx * Rz. out = [x, y, z] radians. */
    fun toEulerYXZ(q: FloatArray, qo: Int, out: FloatArray) {
        val x = q[qo]; val y = q[qo + 1]; val z = q[qo + 2]; val w = q[qo + 3]
        val r02 = 2f * (x * z + y * w); val r22 = 1f - 2f * (x * x + y * y)
        val r10 = 2f * (x * y + z * w); val r11 = 1f - 2f * (x * x + z * z)
        val r12 = 2f * (y * z - x * w)
        out[0] = asin((-r12).coerceIn(-1f, 1f)); out[1] = atan2(r02, r22); out[2] = atan2(r10, r11)
    }

    fun fromEulerYXZ(x: Float, y: Float, z: Float, out: FloatArray, oo: Int) {
        val qy = floatArrayOf(0f, sin(y * .5f), 0f, cos(y * .5f))
        val qx = floatArrayOf(sin(x * .5f), 0f, 0f, cos(x * .5f))
        val qz = floatArrayOf(0f, 0f, sin(z * .5f), cos(z * .5f))
        val t = FloatArray(4)
        mul(qy, 0, qx, 0, t, 0)
        mul(t, 0, qz, 0, out, oo)
    }
}

/** Column-major 4x4 matrices (OpenGL layout). Left-handed view/projection to match MMD space. */
object M4 {
    fun mul(out: FloatArray, a: FloatArray, b: FloatArray) {
        val t = FloatArray(16)
        for (c in 0..3) for (r in 0..3) {
            var s = 0f
            for (k in 0..3) s += a[k * 4 + r] * b[c * 4 + k]
            t[c * 4 + r] = s
        }
        t.copyInto(out)
    }

    /** Left-handed, +Z forward, GL clip space (z in -1..1, w = z_eye). */
    fun perspectiveLH(out: FloatArray, fovDeg: Float, aspect: Float, near: Float, far: Float) {
        out.fill(0f)
        val f = 1f / tan(Math.toRadians(fovDeg.toDouble()).toFloat() * 0.5f)
        out[0] = f / aspect; out[5] = f
        out[10] = (far + near) / (far - near); out[11] = 1f
        out[14] = -2f * far * near / (far - near)
    }

    fun lookAtLH(out: FloatArray, ex: Float, ey: Float, ez: Float, tx: Float, ty: Float, tz: Float,
                 ux: Float, uy: Float, uz: Float) {
        var zx = tx - ex; var zy = ty - ey; var zz = tz - ez
        val zl = sqrt(zx * zx + zy * zy + zz * zz).coerceAtLeast(1e-6f)
        zx /= zl; zy /= zl; zz /= zl
        var xx = uy * zz - uz * zy; var xy = uz * zx - ux * zz; var xz = ux * zy - uy * zx
        val xl = sqrt(xx * xx + xy * xy + xz * xz).coerceAtLeast(1e-6f)
        xx /= xl; xy /= xl; xz /= xl
        val yx = zy * xz - zz * xy; val yy = zz * xx - zx * xz; val yz = zx * xy - zy * xx
        out[0] = xx; out[4] = xy; out[8] = xz; out[12] = -(xx * ex + xy * ey + xz * ez)
        out[1] = yx; out[5] = yy; out[9] = yz; out[13] = -(yx * ex + yy * ey + yz * ez)
        out[2] = zx; out[6] = zy; out[10] = zz; out[14] = -(zx * ex + zy * ey + zz * ez)
        out[3] = 0f; out[7] = 0f; out[11] = 0f; out[15] = 1f
    }
}

/** Applies R = Ry * Rx * Rz (MMD camera / YawPitchRoll order) to v in place. */
fun eulerRotate(rx: Float, ry: Float, rz: Float, v: FloatArray) {
    var x = v[0]; var y = v[1]; var z = v[2]
    var c = cos(rz); var s = sin(rz)
    var nx = c * x - s * y; var ny = s * x + c * y; x = nx; y = ny
    c = cos(rx); s = sin(rx)
    ny = c * y - s * z; var nz = s * y + c * z; y = ny; z = nz
    c = cos(ry); s = sin(ry)
    nx = c * x + s * z; nz = -s * x + c * z; x = nx; z = nz
    v[0] = x; v[1] = y; v[2] = z
}
