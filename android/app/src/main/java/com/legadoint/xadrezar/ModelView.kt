package com.legadoint.xadrezar

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max

const val TEX_VS = """
uniform mat4 uMVP;
uniform mat4 uModel;
attribute vec3 aPos;
attribute vec3 aNor;
attribute vec2 aUv;
varying vec3 vN;
varying vec3 vW;
varying vec2 vUv;
void main() {
  vN = (uModel * vec4(aNor, 0.0)).xyz;
  vW = (uModel * vec4(aPos, 1.0)).xyz;
  vUv = aUv;
  gl_Position = uMVP * vec4(aPos, 1.0);
}
"""

const val TEX_FS = """
precision mediump float;
uniform vec4 uColor;
uniform float uHasTex;
uniform sampler2D uTex;
uniform float uCut;
uniform vec3 uL;
uniform vec3 uUp;
varying vec3 vN;
varying vec3 vW;
varying vec2 vUv;
void main() {
  vec4 base = uColor;
  if (uHasTex > 0.5) base *= texture2D(uTex, vUv);
  if (uCut >= 0.0 && base.a < uCut) discard;
  vec3 n = normalize(vN);
  vec3 V = normalize(-vW);
  if (dot(n, V) < 0.0) n = -n;
  vec3 L = normalize(uL);
  float d = max(dot(n, L), 0.0);
  float hemi = 0.55 + 0.45 * dot(n, normalize(uUp));
  vec3 H = normalize(L + V);
  float sp = pow(max(dot(n, H), 0.0), 32.0) * 0.12;
  vec3 c = base.rgb * (0.45 * hemi + 0.65 * d) + vec3(sp);
  gl_FragColor = vec4(c, uCut >= 0.0 ? 1.0 : base.a);
}
"""

/** O modelo já enviado para a placa de vídeo, pronto para desenhar. */
class ModelView(val g: Gltf, val name: String) {
    private class GpuPrim(val vbo: Int, val uvbo: Int, val ibo: Int, val count: Int, val p: Gltf.Prim, val buf: FloatBuffer)

    private val gpu = ArrayList<GpuPrim>()
    private val tex = HashMap<Int, Int>()
    var anim = if (g.animations.isNotEmpty()) 0 else -1
    private val t0 = SystemClock.uptimeMillis()
    private val animated = g.animations.isNotEmpty()

    /** Maior medida do modelo parado, na unidade do arquivo. */
    val span: Float
        get() { val b = g.bounds; return max(max(b[3] - b[0], b[4] - b[1]), max(b[5] - b[2], 1e-6f)) }

    fun upload() {
        for (p in g.prims) {
            val ids = IntArray(3)
            GLES20.glGenBuffers(3, ids, 0)
            val nv = p.pos.size / 3
            val inter = ByteBuffer.allocateDirect(nv * 24).order(ByteOrder.nativeOrder()).asFloatBuffer()
            fill(inter, p)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, nv * 24, inter, if (animated) GLES20.GL_DYNAMIC_DRAW else GLES20.GL_STATIC_DRAW)
            val uv = p.uv ?: FloatArray(nv * 2)
            val ub = floatBuffer(uv)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[1])
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, uv.size * 4, ub, GLES20.GL_STATIC_DRAW)
            val ib = ByteBuffer.allocateDirect(p.idx.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
            ib.put(p.idx); ib.position(0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ids[2])
            GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, p.idx.size * 4, ib, GLES20.GL_STATIC_DRAW)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
            gpu.add(GpuPrim(ids[0], ids[1], ids[2], p.idx.size, p, inter))
            val m = g.materials.getOrNull(p.material)
            if (m != null && m.image >= 0 && !tex.containsKey(m.image)) tex[m.image] = loadTexture(m.image)
        }
    }

    private fun fill(b: FloatBuffer, p: Gltf.Prim) {
        b.position(0)
        val nv = p.outPos.size / 3
        for (v in 0 until nv) {
            b.put(p.outPos[v * 3]); b.put(p.outPos[v * 3 + 1]); b.put(p.outPos[v * 3 + 2])
            b.put(p.outNor[v * 3]); b.put(p.outNor[v * 3 + 1]); b.put(p.outNor[v * 3 + 2])
        }
        b.position(0)
    }

    private fun loadTexture(img: Int): Int {
        val im = g.images.getOrNull(img) ?: return 0
        if (im.bytes.isEmpty()) return 0
        val o = BitmapFactory.Options(); o.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(im.bytes, 0, im.bytes.size, o)
        var ss = 1
        while (max(o.outWidth, o.outHeight) / ss > 2048) ss *= 2
        val o2 = BitmapFactory.Options(); o2.inSampleSize = ss; o2.inPreferredConfig = Bitmap.Config.ARGB_8888
        val bmp = BitmapFactory.decodeByteArray(im.bytes, 0, im.bytes.size, o2) ?: return 0
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        bmp.recycle()
        return t[0]
    }

    /** Avança a animação e manda as posições novas para a placa. */
    fun update() {
        if (!animated || anim < 0) return
        val t = (SystemClock.uptimeMillis() - t0) / 1000f
        g.pose(anim, t)
        for (gp in gpu) {
            fill(gp.buf, gp.p)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, gp.vbo)
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, gp.p.outPos.size * 8, gp.buf)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun stopAnim() {
        anim = -1
        g.pose(-1, 0f)
        for (gp in gpu) {
            fill(gp.buf, gp.p)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, gp.vbo)
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, gp.p.outPos.size * 8, gp.buf)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun draw(prog: Program, proj: FloatArray, model: FloatArray, l: FloatArray, up: FloatArray) {
        val mvp = FloatArray(16)
        Matrix.multiplyMM(mvp, 0, proj, 0, model, 0)
        GLES20.glUseProgram(prog.id)
        GLES20.glUniformMatrix4fv(prog.uni("uMVP"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(prog.uni("uModel"), 1, false, model, 0)
        GLES20.glUniform3f(prog.uni("uL"), l[0], l[1], l[2])
        GLES20.glUniform3f(prog.uni("uUp"), up[0], up[1], up[2])
        GLES20.glUniform1i(prog.uni("uTex"), 0)
        val aPos = prog.attr("aPos"); val aNor = prog.attr("aNor"); val aUv = prog.attr("aUv")
        // primeiro os opacos, depois os transparentes
        for (pass in 0..1) for (gp in gpu) {
            val m = g.materials.getOrNull(gp.p.material)
            val blend = m?.blend == true
            if ((pass == 0) == blend) continue
            val c = m?.color ?: floatArrayOf(.8f, .8f, .8f, 1f)
            GLES20.glUniform4f(prog.uni("uColor"), c[0], c[1], c[2], c[3])
            GLES20.glUniform1f(prog.uni("uCut"), if (blend) -1f else (m?.alphaMask?.takeIf { it >= 0f } ?: 0f))
            val t = if (m != null && m.image >= 0) tex[m.image] ?: 0 else 0
            GLES20.glUniform1f(prog.uni("uHasTex"), if (t != 0 && gp.p.uv != null) 1f else 0f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
            GLES20.glDepthMask(!blend)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, gp.vbo)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 24, 0)
            GLES20.glEnableVertexAttribArray(aNor)
            GLES20.glVertexAttribPointer(aNor, 3, GLES20.GL_FLOAT, false, 24, 12)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, gp.uvbo)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 8, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, gp.ibo)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, gp.count, GLES20.GL_UNSIGNED_INT, 0)
            GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aNor); GLES20.glDisableVertexAttribArray(aUv)
        }
        GLES20.glDepthMask(true)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun release() {
        for (gp in gpu) GLES20.glDeleteBuffers(3, intArrayOf(gp.vbo, gp.uvbo, gp.ibo), 0)
        gpu.clear()
        if (tex.isNotEmpty()) GLES20.glDeleteTextures(tex.size, tex.values.toIntArray(), 0)
        tex.clear()
    }

}
