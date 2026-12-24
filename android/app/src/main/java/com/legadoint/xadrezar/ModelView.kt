package com.legadoint.xadrezar

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max

const val PBR_VS = """#version 300 es
uniform mat4 uMVP;
uniform mat4 uMV;
uniform mat4 uLVPM;
in vec3 aPos;
in vec3 aNor;
in vec2 aUv;
out vec3 vP;
out vec3 vN;
out vec2 vUv;
out vec4 vL;
void main() {
  vP = (uMV * vec4(aPos, 1.0)).xyz;
  vN = mat3(uMV) * aNor;
  vUv = aUv;
  vL = uLVPM * vec4(aPos, 1.0);
  gl_Position = uMVP * vec4(aPos, 1.0);
}
"""

const val PBR_FS = """#version 300 es
precision highp float;
in vec3 vP;
in vec3 vN;
in vec2 vUv;
in vec4 vL;
uniform vec4 uBase;
uniform vec2 uMR;
uniform vec3 uEm;
uniform float uNs;
uniform float uOs;
uniform float uCut;
uniform vec4 uHas;
uniform float uHasEm;
uniform float uHasShadow;
uniform sampler2D tBase;
uniform sampler2D tMR;
uniform sampler2D tNor;
uniform sampler2D tOcc;
uniform sampler2D tEm;
uniform highp sampler2D tShadow;
uniform vec3 uL;
uniform vec3 uUp;
out vec4 o;
vec3 lin(vec3 c) { return pow(c, vec3(2.2)); }
float Dg(float h, float a) { float a2 = a * a; float d = h * h * (a2 - 1.0) + 1.0; return a2 / (3.14159 * d * d); }
float Gs(float v, float l, float r) { float k = (r + 1.0) * (r + 1.0) / 8.0; return v / (v * (1.0 - k) + k) * l / (l * (1.0 - k) + k); }
vec3 env(vec3 R) {
  float h = dot(R, normalize(uUp));
  vec3 sky = vec3(0.70, 0.78, 0.92), ground = vec3(0.30, 0.25, 0.20), hor = vec3(1.0, 0.95, 0.88);
  return h > 0.0 ? mix(hor, sky, pow(h, 0.5)) : mix(hor, ground, pow(-h, 0.4));
}
float shadowAt() {
  if (uHasShadow < 0.5) return 1.0;
  vec3 c = vL.xyz / vL.w * 0.5 + 0.5;
  if (c.x < 0.0 || c.x > 1.0 || c.y < 0.0 || c.y > 1.0 || c.z > 1.0) return 1.0;
  vec2 px = 1.0 / vec2(textureSize(tShadow, 0));
  float s = 0.0;
  for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) {
    float d = texture(tShadow, c.xy + vec2(float(x), float(y)) * px).r;
    s += (c.z - 0.004 > d) ? 0.0 : 1.0;
  }
  return s / 9.0;
}
void main() {
  vec4 b = uBase;
  if (uHas.x > 0.5) { vec4 t = texture(tBase, vUv); b *= vec4(lin(t.rgb), t.a); }
  if (uCut >= 0.0 && b.a < uCut) discard;
  float met = uMR.x, rough = uMR.y;
  if (uHas.y > 0.5) { vec4 t = texture(tMR, vUv); rough *= t.g; met *= t.b; }
  rough = clamp(rough, 0.05, 1.0);
  vec3 N = normalize(vN);
  vec3 V = normalize(-vP);
  if (!gl_FrontFacing) N = -N;
  if (uHas.z > 0.5) {
    vec3 dp1 = dFdx(vP), dp2 = dFdy(vP);
    vec2 du1 = dFdx(vUv), du2 = dFdy(vUv);
    vec3 d2 = cross(dp2, N), d1 = cross(N, dp1);
    vec3 T = d2 * du1.x + d1 * du2.x;
    vec3 B = d2 * du1.y + d1 * du2.y;
    float im = inversesqrt(max(max(dot(T, T), dot(B, B)), 1e-20));
    vec3 n = texture(tNor, vUv).xyz * 2.0 - 1.0;
    n.xy *= uNs;
    N = normalize(T * im * n.x - B * im * n.y + N * n.z);
  }
  float ao = 1.0;
  if (uHas.w > 0.5) ao = 1.0 + uOs * (texture(tOcc, vUv).r - 1.0);
  vec3 L = normalize(uL);
  vec3 H = normalize(L + V);
  float NdL = max(dot(N, L), 0.0), NdV = max(dot(N, V), 1e-3), NdH = max(dot(N, H), 0.0), VdH = max(dot(V, H), 0.0);
  vec3 f0 = mix(vec3(0.04), b.rgb, met);
  vec3 F = f0 + (1.0 - f0) * pow(1.0 - VdH, 5.0);
  vec3 spec = Dg(NdH, rough * rough) * Gs(NdV, NdL, rough) * F / (4.0 * NdV * max(NdL, 1e-3) + 1e-4);
  vec3 kd = (1.0 - F) * (1.0 - met);
  float sh = shadowAt();
  vec3 sun = vec3(1.0, 0.96, 0.90) * 2.8;
  vec3 direct = (kd * b.rgb / 3.14159 + spec) * sun * NdL * sh;
  float hemi = dot(N, normalize(uUp)) * 0.5 + 0.5;
  vec3 amb = b.rgb * (1.0 - met) * mix(vec3(0.26, 0.22, 0.19), vec3(0.55, 0.60, 0.70), hemi) * ao;
  vec3 R = reflect(-V, N);
  vec3 Fa = f0 + (max(vec3(1.0 - rough), f0) - f0) * pow(1.0 - NdV, 5.0);
  vec3 refl = env(R) * Fa * ao * mix(1.0, 0.3, rough);
  vec3 em = uEm;
  if (uHasEm > 0.5) em *= lin(texture(tEm, vUv).rgb);
  vec3 c = direct + amb + refl + em;
  c = c * (2.51 * c + 0.03) / (c * (2.43 * c + 0.59) + 0.14);
  o = vec4(pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2)), uCut >= 0.0 ? 1.0 : b.a);
}
"""

/** Luz simples, caso a placa não aceite a completa. Usa os mesmos nomes de uniforms. */
const val SIMPLE_VS = """
uniform mat4 uMVP;
uniform mat4 uMV;
attribute vec3 aPos;
attribute vec3 aNor;
attribute vec2 aUv;
varying vec3 vN;
varying vec2 vUv;
void main() { vN = mat3(uMV[0].xyz, uMV[1].xyz, uMV[2].xyz) * aNor; vUv = aUv; gl_Position = uMVP * vec4(aPos, 1.0); }
"""

const val SIMPLE_FS = """
precision mediump float;
uniform vec4 uBase;
uniform vec4 uHas;
uniform float uCut;
uniform sampler2D tBase;
uniform vec3 uL;
uniform vec3 uUp;
varying vec3 vN;
varying vec2 vUv;
void main() {
  vec4 b = uBase;
  if (uHas.x > 0.5) b *= texture2D(tBase, vUv);
  if (uCut >= 0.0 && b.a < uCut) discard;
  vec3 n = normalize(vN);
  float d = abs(dot(n, normalize(uL)));
  float h = 0.55 + 0.45 * dot(n, normalize(uUp));
  gl_FragColor = vec4(b.rgb * (0.45 * h + 0.65 * d), uCut >= 0.0 ? 1.0 : b.a);
}
"""

const val DEPTH_VS = """#version 300 es
uniform mat4 uLVPM;
in vec3 aPos;
void main() { gl_Position = uLVPM * vec4(aPos, 1.0); }
"""

const val DEPTH_FS = """#version 300 es
precision mediump float;
void main() { }
"""

/** Chão invisível que só mostra a sombra do modelo. */
const val FLOOR_VS = """#version 300 es
uniform mat4 uMVPb;
uniform mat4 uLVP;
uniform mat4 uModel;
in vec3 aPos;
out vec4 vL;
out vec2 vXZ;
void main() {
  vec4 p = uModel * vec4(aPos, 1.0);
  vL = uLVP * p;
  vXZ = aPos.xz * 2.0;
  gl_Position = uMVPb * p;
}
"""

const val FLOOR_FS = """#version 300 es
precision highp float;
in vec4 vL;
in vec2 vXZ;
uniform highp sampler2D tShadow;
uniform float uBlob;
out vec4 o;
void main() {
  vec3 c = vL.xyz / vL.w * 0.5 + 0.5;
  float s = 1.0;
  if (c.x > 0.0 && c.x < 1.0 && c.y > 0.0 && c.y < 1.0 && c.z < 1.0) {
    vec2 px = 1.0 / vec2(textureSize(tShadow, 0));
    s = 0.0;
    for (int x = -2; x <= 2; x++) for (int y = -2; y <= 2; y++) {
      float d = texture(tShadow, c.xy + vec2(float(x), float(y)) * px * 1.5).r;
      s += (c.z - 0.002 > d) ? 0.0 : 1.0;
    }
    s /= 25.0;
  }
  float r = length(vXZ);
  float fade = clamp(1.0 - r, 0.0, 1.0);
  float blob = exp(-r * r * 30.0 / max(uBlob, 0.01)) * 0.22;
  o = vec4(0.0, 0.0, 0.0, max((1.0 - s) * 0.55, blob) * fade);
}
"""

/** Mapa de sombra: a profundidade vista da luz. */
class ShadowMap(val size: Int = 1024) {
    val tex: Int
    private val fbo: Int
    val ok: Boolean

    init {
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); tex = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, size, size, 0, GLES20.GL_DEPTH_COMPONENT, GLES20.GL_UNSIGNED_INT, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val f = IntArray(1); GLES20.glGenFramebuffers(1, f, 0); fbo = f[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_TEXTURE_2D, tex, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES20.GL_NONE), 0)
        GLES30.glReadBuffer(GLES20.GL_NONE)
        ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    fun begin() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, size, size)
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(true)
        GLES20.glColorMask(false, false, false, false)
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glPolygonOffset(1.5f, 4f)
    }

    fun end(vw: Int, vh: Int) {
        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glColorMask(true, true, true, true)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, vw, vh)
    }
}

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
            if (m != null) for (im in intArrayOf(m.image, m.mrImage, m.normalImage, m.occImage, m.emissiveImage))
                if (im >= 0 && !tex.containsKey(im)) tex[im] = loadTexture(im)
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

    fun drawDepth(prog: Program, lvpm: FloatArray) {
        GLES20.glUseProgram(prog.id)
        GLES20.glUniformMatrix4fv(prog.uni("uLVPM"), 1, false, lvpm, 0)
        val aPos = prog.attr("aPos")
        for (gp in gpu) {
            val m = g.materials.getOrNull(gp.p.material)
            if (m?.blend == true) continue
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, gp.vbo)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 24, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, gp.ibo)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, gp.count, GLES20.GL_UNSIGNED_INT, 0)
            GLES20.glDisableVertexAttribArray(aPos)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun bindTex(unit: Int, img: Int, prog: Program, name: String): Boolean {
        val t = if (img >= 0) tex[img] ?: 0 else 0
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
        GLES20.glUniform1i(prog.uni(name), unit)
        return t != 0
    }

    /** mv: modelo -> câmera; mvp: modelo -> tela; lvpm: modelo -> luz (para a sombra). */
    fun draw(prog: Program, mv: FloatArray, mvp: FloatArray, lvpm: FloatArray, l: FloatArray, up: FloatArray, shadowTex: Int) {
        GLES20.glUseProgram(prog.id)
        GLES20.glUniformMatrix4fv(prog.uni("uMVP"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(prog.uni("uMV"), 1, false, mv, 0)
        GLES20.glUniformMatrix4fv(prog.uni("uLVPM"), 1, false, lvpm, 0)
        GLES20.glUniform3f(prog.uni("uL"), l[0], l[1], l[2])
        GLES20.glUniform3f(prog.uni("uUp"), up[0], up[1], up[2])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, shadowTex)
        GLES20.glUniform1i(prog.uni("tShadow"), 5)
        GLES20.glUniform1f(prog.uni("uHasShadow"), if (shadowTex != 0) 1f else 0f)
        val aPos = prog.attr("aPos"); val aNor = prog.attr("aNor"); val aUv = prog.attr("aUv")
        for (pass in 0..1) for (gp in gpu) {
            val m = g.materials.getOrNull(gp.p.material)
            val blend = m?.blend == true
            if ((pass == 0) == blend) continue
            val c = m?.color ?: floatArrayOf(.8f, .8f, .8f, 1f)
            GLES20.glUniform4f(prog.uni("uBase"), c[0], c[1], c[2], c[3])
            GLES20.glUniform2f(prog.uni("uMR"), m?.metallic ?: 0f, m?.roughness ?: .8f)
            val e = m?.emissive ?: floatArrayOf(0f, 0f, 0f)
            GLES20.glUniform3f(prog.uni("uEm"), e[0], e[1], e[2])
            GLES20.glUniform1f(prog.uni("uNs"), m?.normalScale ?: 1f)
            GLES20.glUniform1f(prog.uni("uOs"), m?.occStrength ?: 1f)
            GLES20.glUniform1f(prog.uni("uCut"), if (blend) -1f else (m?.alphaMask?.takeIf { it >= 0f } ?: 0f))
            val hasUv = gp.p.uv != null
            val hb = bindTex(0, m?.image ?: -1, prog, "tBase") && hasUv
            val hm = bindTex(1, m?.mrImage ?: -1, prog, "tMR") && hasUv
            val hn = bindTex(2, m?.normalImage ?: -1, prog, "tNor") && hasUv
            val ho = bindTex(3, m?.occImage ?: -1, prog, "tOcc") && hasUv
            val he = bindTex(4, m?.emissiveImage ?: -1, prog, "tEm") && hasUv
            GLES20.glUniform4f(prog.uni("uHas"), if (hb) 1f else 0f, if (hm) 1f else 0f, if (hn) 1f else 0f, if (ho) 1f else 0f)
            GLES20.glUniform1f(prog.uni("uHasEm"), if (he) 1f else 0f)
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
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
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
