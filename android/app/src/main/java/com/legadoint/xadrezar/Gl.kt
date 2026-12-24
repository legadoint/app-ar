package com.legadoint.xadrezar

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

fun floatBuffer(a: FloatArray): FloatBuffer {
    val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    b.put(a); b.position(0)
    return b
}

class Program(vs: String, fs: String) {
    val id: Int

    init {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, v)
        GLES20.glAttachShader(id, f)
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("link: " + GLES20.glGetProgramInfoLog(id))
    }

    fun attr(n: String) = GLES20.glGetAttribLocation(id, n)
    fun uni(n: String) = GLES20.glGetUniformLocation(id, n)

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }
}

/** Malha simples: posição + normal intercaladas, triângulos soltos. */
class Mesh(data: FloatArray) {
    val count = data.size / 6
    private val vbo: Int

    init {
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        vbo = ids[0]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, floatBuffer(data), GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun draw(aPos: Int, aNor: Int) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 24, 0)
        if (aNor >= 0) {
            GLES20.glEnableVertexAttribArray(aNor)
            GLES20.glVertexAttribPointer(aNor, 3, GLES20.GL_FLOAT, false, 24, 12)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)
        GLES20.glDisableVertexAttribArray(aPos)
        if (aNor >= 0) GLES20.glDisableVertexAttribArray(aNor)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun release() {
        GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
    }
}

/** Monta malhas na CPU. Rotação em Y com a mesma convenção do android.opengl.Matrix. */
class MeshBuilder {
    private val out = ArrayList<Float>(4096)

    private fun v(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float) {
        out.add(x); out.add(y); out.add(z); out.add(nx); out.add(ny); out.add(nz)
    }

    private class Xf(val ry: Float, val tx: Float, val ty: Float, val tz: Float) {
        val c = cos(ry); val s = sin(ry)
        fun px(x: Float, z: Float) = x * c + z * s + tx
        fun pz(x: Float, z: Float) = -x * s + z * c + tz
        fun nx(x: Float, z: Float) = x * c + z * s
        fun nz(x: Float, z: Float) = -x * s + z * c
    }

    private fun tri(xf: Xf, p: Array<FloatArray>, n: Array<FloatArray>) {
        for (i in 0 until 3) {
            val a = p[i]; val m = n[i]
            v(xf.px(a[0], a[2]), a[1] + xf.ty, xf.pz(a[0], a[2]), xf.nx(m[0], m[2]), m[1], xf.nz(m[0], m[2]))
        }
    }

    fun lathe(pts: List<FloatArray>, segs: Int = 40, ry: Float = 0f, at: FloatArray = floatArrayOf(0f, 0f, 0f)): MeshBuilder {
        val xf = Xf(ry, at[0], at[1], at[2])
        for (i in 0 until pts.size - 1) {
            val r0 = pts[i][0]; val y0 = pts[i][1]; val r1 = pts[i + 1][0]; val y1 = pts[i + 1][1]
            var nr = y1 - y0; var ny = -(r1 - r0)
            val l = sqrt(nr * nr + ny * ny)
            if (l < 1e-6f) continue
            nr /= l; ny /= l
            for (j in 0 until segs) {
                val a0 = (j.toFloat() / segs * Math.PI * 2).toFloat()
                val a1 = ((j + 1).toFloat() / segs * Math.PI * 2).toFloat()
                val c0 = cos(a0); val s0 = sin(a0); val c1 = cos(a1); val s1 = sin(a1)
                val p00 = floatArrayOf(r0 * c0, y0, r0 * s0); val p01 = floatArrayOf(r0 * c1, y0, r0 * s1)
                val p10 = floatArrayOf(r1 * c0, y1, r1 * s0); val p11 = floatArrayOf(r1 * c1, y1, r1 * s1)
                val n0 = floatArrayOf(nr * c0, ny, nr * s0); val n1 = floatArrayOf(nr * c1, ny, nr * s1)
                tri(xf, arrayOf(p00, p10, p11), arrayOf(n0, n0, n1))
                tri(xf, arrayOf(p00, p11, p01), arrayOf(n0, n1, n1))
            }
        }
        return this
    }

    fun sphere(r: Float, at: FloatArray, rings: Int = 14, segs: Int = 24): MeshBuilder {
        val xf = Xf(0f, at[0], at[1], at[2])
        fun pt(i: Int, j: Int): FloatArray {
            val th = (i.toFloat() / rings * Math.PI).toFloat()
            val ph = (j.toFloat() / segs * Math.PI * 2).toFloat()
            return floatArrayOf(sin(th) * cos(ph), cos(th), sin(th) * sin(ph))
        }
        fun sc(n: FloatArray) = floatArrayOf(n[0] * r, n[1] * r, n[2] * r)
        for (i in 0 until rings) for (j in 0 until segs) {
            val a = pt(i, j); val b = pt(i + 1, j); val c = pt(i + 1, j + 1); val d = pt(i, j + 1)
            tri(xf, arrayOf(sc(a), sc(b), sc(c)), arrayOf(a, b, c))
            tri(xf, arrayOf(sc(a), sc(c), sc(d)), arrayOf(a, c, d))
        }
        return this
    }

    fun box(sx: Float, sy: Float, sz: Float, at: FloatArray, ry: Float = 0f): MeshBuilder {
        val xf = Xf(ry, at[0], at[1], at[2])
        val hx = sx / 2; val hy = sy / 2; val hz = sz / 2
        val faces = arrayOf(
            floatArrayOf(1f, 0f, 0f), floatArrayOf(-1f, 0f, 0f), floatArrayOf(0f, 1f, 0f),
            floatArrayOf(0f, -1f, 0f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, -1f)
        )
        for (n in faces) {
            // dois eixos perpendiculares à normal
            val u = if (abs(n[1]) > 0.5f) floatArrayOf(1f, 0f, 0f) else floatArrayOf(0f, 1f, 0f)
            val w = floatArrayOf(n[1] * u[2] - n[2] * u[1], n[2] * u[0] - n[0] * u[2], n[0] * u[1] - n[1] * u[0])
            fun corner(a: Float, b: Float) = floatArrayOf(
                (n[0] + u[0] * a + w[0] * b) * hx, (n[1] + u[1] * a + w[1] * b) * hy, (n[2] + u[2] * a + w[2] * b) * hz
            )
            val p0 = corner(-1f, -1f); val p1 = corner(1f, -1f); val p2 = corner(1f, 1f); val p3 = corner(-1f, 1f)
            tri(xf, arrayOf(p0, p1, p2), arrayOf(n, n, n))
            tri(xf, arrayOf(p0, p2, p3), arrayOf(n, n, n))
        }
        return this
    }

    /** Polígono no plano XY, com espessura em Z. */
    fun extrude(poly: List<FloatArray>, depth: Float, ry: Float = 0f, at: FloatArray = floatArrayOf(0f, 0f, 0f)): MeshBuilder {
        val xf = Xf(ry, at[0], at[1], at[2])
        var pts = poly
        var area = 0f
        for (i in pts.indices) { val a = pts[i]; val b = pts[(i + 1) % pts.size]; area += a[0] * b[1] - b[0] * a[1] }
        if (area < 0) pts = pts.reversed()
        val hz = depth / 2
        val front = floatArrayOf(0f, 0f, 1f); val back = floatArrayOf(0f, 0f, -1f)
        for (t in earClip(pts)) {
            val a = pts[t[0]]; val b = pts[t[1]]; val c = pts[t[2]]
            tri(xf, arrayOf(floatArrayOf(a[0], a[1], hz), floatArrayOf(b[0], b[1], hz), floatArrayOf(c[0], c[1], hz)), arrayOf(front, front, front))
            tri(xf, arrayOf(floatArrayOf(a[0], a[1], -hz), floatArrayOf(c[0], c[1], -hz), floatArrayOf(b[0], b[1], -hz)), arrayOf(back, back, back))
        }
        for (i in pts.indices) {
            val a = pts[i]; val b = pts[(i + 1) % pts.size]
            var nx = b[1] - a[1]; var ny = -(b[0] - a[0])
            val l = sqrt(nx * nx + ny * ny); if (l < 1e-6f) continue
            nx /= l; ny /= l
            val n = floatArrayOf(nx, ny, 0f)
            val p0 = floatArrayOf(a[0], a[1], hz); val p1 = floatArrayOf(b[0], b[1], hz)
            val p2 = floatArrayOf(b[0], b[1], -hz); val p3 = floatArrayOf(a[0], a[1], -hz)
            tri(xf, arrayOf(p0, p1, p2), arrayOf(n, n, n))
            tri(xf, arrayOf(p0, p2, p3), arrayOf(n, n, n))
        }
        return this
    }

    /** Quadrado deitado (plano XZ), lado 1, centrado. */
    fun quad(): MeshBuilder {
        val n = floatArrayOf(0f, 1f, 0f); val xf = Xf(0f, 0f, 0f, 0f)
        val p0 = floatArrayOf(-.5f, 0f, -.5f); val p1 = floatArrayOf(.5f, 0f, -.5f)
        val p2 = floatArrayOf(.5f, 0f, .5f); val p3 = floatArrayOf(-.5f, 0f, .5f)
        tri(xf, arrayOf(p0, p2, p1), arrayOf(n, n, n)); tri(xf, arrayOf(p0, p3, p2), arrayOf(n, n, n))
        return this
    }

    /** Anel deitado; inner = 0 vira um disco. Raio externo 1. */
    fun ring(inner: Float, segs: Int = 40): MeshBuilder {
        val n = floatArrayOf(0f, 1f, 0f); val xf = Xf(0f, 0f, 0f, 0f)
        for (j in 0 until segs) {
            val a0 = (j.toFloat() / segs * Math.PI * 2).toFloat(); val a1 = ((j + 1).toFloat() / segs * Math.PI * 2).toFloat()
            val o0 = floatArrayOf(cos(a0), 0f, sin(a0)); val o1 = floatArrayOf(cos(a1), 0f, sin(a1))
            val i0 = floatArrayOf(cos(a0) * inner, 0f, sin(a0) * inner); val i1 = floatArrayOf(cos(a1) * inner, 0f, sin(a1) * inner)
            tri(xf, arrayOf(i0, o1, o0), arrayOf(n, n, n))
            if (inner > 0f) tri(xf, arrayOf(i0, i1, o1), arrayOf(n, n, n))
        }
        return this
    }

    fun build(): Mesh = Mesh(out.toFloatArray())

    companion object {
        /** Triangulação por orelhas, para polígono anti-horário sem furos. */
        fun earClip(p: List<FloatArray>): List<IntArray> {
            val idx = ArrayList<Int>(p.indices.toList())
            val res = ArrayList<IntArray>()
            fun cross(a: FloatArray, b: FloatArray, c: FloatArray) = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
            fun inside(pt: FloatArray, a: FloatArray, b: FloatArray, c: FloatArray) =
                cross(a, b, pt) >= 0 && cross(b, c, pt) >= 0 && cross(c, a, pt) >= 0
            var guard = 0
            while (idx.size > 3 && guard < 1000) {
                guard++
                var cut = false
                for (i in idx.indices) {
                    val ia = idx[(i + idx.size - 1) % idx.size]; val ib = idx[i]; val ic = idx[(i + 1) % idx.size]
                    val a = p[ia]; val b = p[ib]; val c = p[ic]
                    if (cross(a, b, c) <= 0) continue
                    var ok = true
                    for (k in idx) if (k != ia && k != ib && k != ic && inside(p[k], a, b, c)) { ok = false; break }
                    if (!ok) continue
                    res.add(intArrayOf(ia, ib, ic)); idx.removeAt(i); cut = true; break
                }
                if (!cut) break
            }
            if (idx.size == 3) res.add(intArrayOf(idx[0], idx[1], idx[2]))
            return res
        }
    }
}

const val LIT_VS = """
uniform mat4 uMVP;
uniform mat4 uModel;
attribute vec3 aPos;
attribute vec3 aNor;
varying vec3 vN;
varying vec3 vW;
void main() {
  vN = (uModel * vec4(aNor, 0.0)).xyz;
  vW = (uModel * vec4(aPos, 1.0)).xyz;
  gl_Position = uMVP * vec4(aPos, 1.0);
}
"""

const val LIT_FS = """
precision mediump float;
uniform vec3 uColor;
uniform float uLight;
uniform vec3 uCam;
uniform vec3 uL;
uniform vec3 uUp;
varying vec3 vN;
varying vec3 vW;
void main() {
  vec3 n = normalize(vN);
  vec3 V = normalize(uCam - vW);
  if (dot(n, V) < 0.0) n = -n;
  vec3 L = normalize(uL);
  float d = max(dot(n, L), 0.0);
  vec3 H = normalize(L + V);
  float sp = pow(max(dot(n, H), 0.0), 40.0) * 0.3;
  float hemi = 0.55 + 0.45 * dot(n, normalize(uUp));
  vec3 c = uColor * (0.38 * hemi + 0.72 * d) * uLight + vec3(sp) * uLight;
  gl_FragColor = vec4(c, 1.0);
}
"""

const val FLAT_VS = """
uniform mat4 uMVP;
attribute vec3 aPos;
void main() { gl_Position = uMVP * vec4(aPos, 1.0); }
"""

const val FLAT_FS = """
precision mediump float;
uniform vec4 uColor;
void main() { gl_FragColor = uColor; }
"""

/** Imagem da câmera (RGBA) no fundo da tela, cobrindo a tela toda. */
class Background {
    private val texture: Int
    private val prog: Program
    private val aPos: Int
    private val aTex: Int
    private var tw = 0
    private var th = 0
    private val ndc = floatBuffer(FloatArray(8))
    private val tex = floatBuffer(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))
    var hasImage = false
        private set

    init {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        texture = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        prog = Program(
            """
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() { vTex = aTex; gl_Position = vec4(aPos, 0.0, 1.0); }
            """,
            """
            precision mediump float;
            uniform sampler2D uTex;
            varying vec2 vTex;
            void main() { gl_FragColor = vec4(texture2D(uTex, vTex).rgb, 1.0); }
            """
        )
        aPos = prog.attr("aPos")
        aTex = prog.attr("aTex")
    }

    fun upload(buf: java.nio.ByteBuffer, w: Int, h: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        buf.position(0)
        if (w != tw || h != th) {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            tw = w; th = h
        } else {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        }
        hasImage = true
    }

    /** sx, sy: tamanho do retângulo da imagem em relação à tela (>= 1 quando corta). */
    fun draw(sx: Float, sy: Float) {
        if (!hasImage) return
        ndc.position(0)
        ndc.put(floatArrayOf(-sx, -sy, sx, -sy, -sx, sy, sx, sy))
        ndc.position(0); tex.position(0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(prog.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(prog.uni("uTex"), 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, ndc)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, tex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }
}
