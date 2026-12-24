package com.legadoint.xadrezar

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sin
import kotlin.math.sqrt

/** Pequenas contas com matrizes 3x3 (linha a linha) e quatérnios. */
object M3 {
    fun eye() = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(9)
        for (i in 0 until 3) for (j in 0 until 3) {
            var s = 0.0
            for (k in 0 until 3) s += a[i * 3 + k] * b[k * 3 + j]
            r[i * 3 + j] = s
        }
        return r
    }

    fun tr(a: DoubleArray) = doubleArrayOf(a[0], a[3], a[6], a[1], a[4], a[7], a[2], a[5], a[8])

    fun mv(a: DoubleArray, v: DoubleArray) = doubleArrayOf(
        a[0] * v[0] + a[1] * v[1] + a[2] * v[2],
        a[3] * v[0] + a[4] * v[1] + a[5] * v[2],
        a[6] * v[0] + a[7] * v[1] + a[8] * v[2]
    )

    /** Ângulo (radianos) da rotação que leva a em b. */
    fun angle(a: DoubleArray, b: DoubleArray): Double {
        val d = mul(tr(a), b)
        val c = ((d[0] + d[4] + d[8]) - 1.0) / 2.0
        return acos(c.coerceIn(-1.0, 1.0))
    }

    fun toQuat(m: DoubleArray): DoubleArray {
        val t = m[0] + m[4] + m[8]
        val q = DoubleArray(4)
        if (t > 0) {
            val s = sqrt(t + 1.0) * 2
            q[0] = 0.25 * s; q[1] = (m[7] - m[5]) / s; q[2] = (m[2] - m[6]) / s; q[3] = (m[3] - m[1]) / s
        } else if (m[0] > m[4] && m[0] > m[8]) {
            val s = sqrt(1.0 + m[0] - m[4] - m[8]) * 2
            q[0] = (m[7] - m[5]) / s; q[1] = 0.25 * s; q[2] = (m[1] + m[3]) / s; q[3] = (m[2] + m[6]) / s
        } else if (m[4] > m[8]) {
            val s = sqrt(1.0 + m[4] - m[0] - m[8]) * 2
            q[0] = (m[2] - m[6]) / s; q[1] = (m[1] + m[3]) / s; q[2] = 0.25 * s; q[3] = (m[5] + m[7]) / s
        } else {
            val s = sqrt(1.0 + m[8] - m[0] - m[4]) * 2
            q[0] = (m[3] - m[1]) / s; q[1] = (m[2] + m[6]) / s; q[2] = (m[5] + m[7]) / s; q[3] = 0.25 * s
        }
        return q
    }

    fun fromQuat(q: DoubleArray): DoubleArray {
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        val w = q[0] / n; val x = q[1] / n; val y = q[2] / n; val z = q[3] / n
        return doubleArrayOf(
            1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
            2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
            2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)
        )
    }

    /** Interpola entre duas rotações: t = 0 dá a, t = 1 dá b. */
    fun slerp(a: DoubleArray, b: DoubleArray, t: Double): DoubleArray {
        val qa = toQuat(a); val qb = toQuat(b)
        var d = qa[0] * qb[0] + qa[1] * qb[1] + qa[2] * qb[2] + qa[3] * qb[3]
        if (d < 0) { for (i in 0 until 4) qb[i] = -qb[i]; d = -d }
        val q = DoubleArray(4)
        if (d > 0.9995) {
            for (i in 0 until 4) q[i] = qa[i] + (qb[i] - qa[i]) * t
        } else {
            val th = acos(d); val s = sin(th)
            val wa = sin((1 - t) * th) / s; val wb = sin(t * th) / s
            for (i in 0 until 4) q[i] = qa[i] * wa + qb[i] * wb
        }
        return fromQuat(q)
    }

    fun norm(v: DoubleArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])

    @Suppress("unused")
    fun nearlyZero(x: Double) = abs(x) < 1e-9
}
