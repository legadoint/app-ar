package com.legadoint.xadrezar

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Desenha a imagem da câmera e, por cima, o tabuleiro no lugar que o Tracker calculou. */
class BoardRenderer(private val act: MainActivity, private val tracker: Tracker) : GLSurfaceView.Renderer {

    @Volatile var sizeM = 1f

    /* ---------- modo visualizador de modelos ---------- */
    @Volatile var mode = "chess"            // "chess" | "model"
    @Volatile var modelSize = 0.4f          // maior medida do modelo, em metros
    private lateinit var texProg: Program
    private lateinit var depthProg: Program
    private lateinit var floorProg: Program
    private var shadow: ShadowMap? = null
    private var modelView: ModelView? = null
    private var modelData: Gltf? = null
    private var modelName = ""
    @Volatile private var pendingModel: Pair<Gltf, String>? = null
    @Volatile private var pendingAnim: Int? = null
    private val gestures = ConcurrentLinkedQueue<FloatArray>()
    private var dragP0: DoubleArray? = null
    private var dragO0 = doubleArrayOf(0.0, 0.0)

    fun postModel(g: Gltf, name: String) { pendingModel = Pair(g, name) }
    fun setAnim(i: Int) { pendingAnim = i }
    /** kind 0 = começar a arrastar, 1 = arrastando, 2 = pinça (a = fator de tamanho, b = giro em radianos). */
    fun queueGesture(kind: Int, a: Float, b: Float) { gestures.add(floatArrayOf(kind.toFloat(), a, b)) }
    private val taps = ConcurrentLinkedQueue<FloatArray>()

    private val lock = Any()
    private var pendingModels: String? = null
    private var pendingScene: String? = null
    private var lastModels: String? = null

    private lateinit var bg: Background
    private lateinit var lit: Program
    private lateinit var flat: Program
    private var vw = 1
    private var vh = 1
    private var lastSeq = -1L

    // última pose recebida
    private var iw = 0; private var ih = 0
    private var fx = 0.0; private var fy = 0.0; private var cx = 0.0; private var cy = 0.0
    private val rcw = DoubleArray(9); private val tw = DoubleArray(3)
    private var placed = false; private var ox = 0.0; private var oy = 0.0; private var psi = 0.0
    private var reticle = false; private var rx = 0.0; private var ry = 0.0; private var rpsi = 0.0

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)
    private val model = FloatArray(16)
    private val boardM = FloatArray(16)
    private val tmp = FloatArray(16)
    private val world = FloatArray(16)
    private val lDir = FloatArray(4)
    private val up = FloatArray(4)

    private val pieceMesh = HashMap<String, Mesh>()
    private var cube: Mesh? = null
    private var quad: Mesh? = null
    private var disc: Mesh? = null
    private var ring: Mesh? = null
    private var reticleRing: Mesh? = null

    private var colW = floatArrayOf(.95f, .92f, .87f)
    private var colB = floatArrayOf(.17f, .15f, .14f)
    private var colLight = floatArrayOf(.94f, .87f, .76f)
    private var colDark = floatArrayOf(.55f, .36f, .23f)
    private var colFrame = floatArrayOf(.29f, .20f, .13f)
    private val markCol = HashMap<String, FloatArray>().apply {
        put("last", floatArrayOf(1f, .85f, .29f, .45f)); put("sel", floatArrayOf(.22f, .78f, 1f, .6f))
        put("dot", floatArrayOf(.1f, .49f, 1f, .75f)); put("ring", floatArrayOf(.1f, .49f, 1f, .75f))
        put("chk", floatArrayOf(1f, .23f, .23f, .6f))
    }
    private var frameSize = 9f
    private var thickness = .35f

    private class P(val id: Int, var t: String, val c: String, var x: Float, var z: Float) {
        var fx = x; var fz = z; var tx = x; var tz = z
        var t0 = 0L; var dur = 0L; var hop = 0f; var y = 0f
        var nextType: String? = null
        var dying = false; var dieT0 = 0L; var scale = 1f
    }
    private val pieces = LinkedHashMap<Int, P>()
    private var marks = ArrayList<Pair<String, String>>()

    fun postModels(json: String) = synchronized(lock) { pendingModels = json }
    fun postScene(json: String) = synchronized(lock) { pendingScene = json }
    fun queueTap(x: Float, y: Float) { taps.add(floatArrayOf(x, y)) }

    /* ---------- ajuste dos cantos com os dedos ---------- */
    @Volatile var adjusting = false
    private val cornerMoves = ConcurrentLinkedQueue<FloatArray>()
    private var adjFrame = 0
    fun queueCorner(i: Int, x: Float, y: Float) { cornerMoves.add(floatArrayOf(i.toFloat(), x, y)) }

    /** Cantos do tabuleiro no chão (mundo), na ordem: perto-esq, perto-dir, longe-dir, longe-esq. */
    private fun worldCorners(): Array<DoubleArray> {
        val h = sizeM * frameSize / 8.0 / 2.0
        val c = cos(psi); val sn = sin(psi)
        val loc = arrayOf(doubleArrayOf(-h, h), doubleArrayOf(h, h), doubleArrayOf(h, -h), doubleArrayOf(-h, -h))
        // x do tabuleiro = (c, sn), z do tabuleiro = (sn, -c)
        return Array(4) { i -> doubleArrayOf(ox + loc[i][0] * c + loc[i][1] * sn, oy + loc[i][0] * sn - loc[i][1] * c) }
    }

    /** Ponto da tela (0..1) -> ponto do chão no mundo, ou null. */
    private fun screenToFloor(nx: Float, ny: Float): DoubleArray? {
        val m = FloatArray(16); val inv = FloatArray(16)
        Matrix.multiplyMM(m, 0, proj, 0, view, 0)
        if (!Matrix.invertM(inv, 0, m, 0)) return null
        val x = nx * 2f - 1f; val y = 1f - ny * 2f
        val a = FloatArray(4); val b = FloatArray(4)
        Matrix.multiplyMV(a, 0, inv, 0, floatArrayOf(x, y, -1f, 1f), 0)
        Matrix.multiplyMV(b, 0, inv, 0, floatArrayOf(x, y, 1f, 1f), 0)
        for (i in 0 until 3) { a[i] /= a[3]; b[i] /= b[3] }
        val dz = b[2] - a[2]
        if (abs(dz) < 1e-6f) return null
        val t = -a[2] / dz
        if (t < 0f || t > 1f) return null
        return doubleArrayOf((a[0] + (b[0] - a[0]) * t).toDouble(), (a[1] + (b[1] - a[1]) * t).toDouble())
    }

    private fun worldToScreen(p: DoubleArray): FloatArray? {
        val m = FloatArray(16); val v = FloatArray(4)
        Matrix.multiplyMM(m, 0, proj, 0, view, 0)
        Matrix.multiplyMV(v, 0, m, 0, floatArrayOf(p[0].toFloat(), p[1].toFloat(), 0f, 1f), 0)
        if (v[3] <= 0f) return null
        return floatArrayOf((v[0] / v[3] + 1f) / 2f, (1f - v[1] / v[3]) / 2f)
    }

    private fun handleCorners() {
        var changed = false
        var pts = worldCorners()
        while (true) {
            val mv = cornerMoves.poll() ?: break
            val i = mv[0].toInt(); if (i !in 0..3) continue
            val p = screenToFloor(mv[1], mv[2]) ?: continue
            pts[i] = p
            // encaixa o melhor quadrado nos quatro pontos
            val cxw = pts.sumOf { it[0] } / 4; val cyw = pts.sumOf { it[1] } / 4
            val bx = doubleArrayOf((pts[1][0] - pts[0][0] + pts[2][0] - pts[3][0]) / 2, (pts[1][1] - pts[0][1] + pts[2][1] - pts[3][1]) / 2)
            val bz = doubleArrayOf((pts[0][0] - pts[3][0] + pts[1][0] - pts[2][0]) / 2, (pts[0][1] - pts[3][1] + pts[1][1] - pts[2][1]) / 2)
            val vx = bx[0] - bz[1]; val vy = bx[1] + bz[0]
            val side = (0 until 4).sumOf { k -> val a = pts[k]; val b = pts[(k + 1) % 4]; kotlin.math.hypot(a[0] - b[0], a[1] - b[1]) } / 4
            ox = cxw; oy = cyw; psi = kotlin.math.atan2(vy, vx)
            sizeM = (side * 8 / frameSize).toFloat().coerceIn(0.3f, 3.5f)
            tracker.setBoard(ox, oy, psi)
            pts = worldCorners()
            changed = true
        }
        if (changed) act.sendSize(sizeM)
        if (++adjFrame % 4 == 0 || changed) {
            val arr = JSONArray()
            for (p in pts) { val sp = worldToScreen(p) ?: return; arr.put(JSONArray().put(sp[0].toDouble()).put(sp[1].toDouble())) }
            act.sendJs(JSONObject().put("type", "corners").put("pts", arr))
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.08f, 0.05f, 0.03f, 1f)
        bg = Background()
        lit = Program(LIT_VS, LIT_FS)
        flat = Program(FLAT_VS, FLAT_FS)
        // se a placa não aceitar o sombreado completo, usa um mais simples em vez de fechar o app
        texProg = try { Program(PBR_VS, PBR_FS) } catch (e: Throwable) {
            act.sendMessage("Usando a luz simples neste celular.")
            Program(SIMPLE_VS, SIMPLE_FS)
        }
        val dp = try { Program(DEPTH_VS, DEPTH_FS) } catch (e: Throwable) { null }
        val fp = try { Program(FLOOR_VS, FLOOR_FS) } catch (e: Throwable) { null }
        depthProg = dp ?: flat
        floorProg = fp ?: flat
        shadow = if (dp != null && fp != null) try { ShadowMap().takeIf { it.ok } } catch (e: Throwable) { null } else null
        modelView = null
        modelData?.let { d -> if (pendingModel == null) pendingModel = Pair(d, modelName) }
        cube = MeshBuilder().box(1f, 1f, 1f, floatArrayOf(0f, 0f, 0f)).build()
        quad = MeshBuilder().quad().build()
        disc = MeshBuilder().ring(0f).build()
        ring = MeshBuilder().ring(.78f).build()
        reticleRing = MeshBuilder().ring(.7f).build()
        pieceMesh.clear()
        lastSeq = -1L
        synchronized(lock) { if (pendingModels == null) pendingModels = lastModels }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        vw = width; vh = height
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        tracker.withLatest { o ->
            val b = o.buf
            if (b != null && o.seq != lastSeq) {
                lastSeq = o.seq
                bg.upload(b, o.w, o.h)
                iw = o.w; ih = o.h; fx = o.fx; fy = o.fy; cx = o.cx; cy = o.cy
                System.arraycopy(o.rcw, 0, rcw, 0, 9); System.arraycopy(o.t, 0, tw, 0, 3)
                placed = o.placed; ox = o.ox; oy = o.oy; psi = o.psi
                reticle = o.reticle; rx = o.rx; ry = o.ry; rpsi = o.rpsi
            }
        }
        applyPending()
        if (iw == 0) return

        // imagem cobrindo a tela, cortando as sobras
        val s = max(vw.toDouble() / iw, vh.toDouble() / ih)
        val x0 = (vw - iw * s) / 2; val y0 = (vh - ih * s) / 2
        bg.draw((iw * s / vw).toFloat(), (ih * s / vh).toFloat())

        // projeção com a lente da câmera, em pixels da tela
        val sfx = fx * s; val sfy = fy * s; val scx = cx * s + x0; val scy = cy * s + y0
        val n = 0.03f; val f = 60f
        java.util.Arrays.fill(proj, 0f)
        proj[0] = (2 * sfx / vw).toFloat()
        proj[5] = (2 * sfy / vh).toFloat()
        proj[8] = (1 - 2 * scx / vw).toFloat()
        proj[9] = (2 * scy / vh - 1).toFloat()
        proj[10] = -(f + n) / (f - n)
        proj[11] = -1f
        proj[14] = -2 * f * n / (f - n)

        // vista: mundo -> câmera (OpenCV) -> câmera (OpenGL: y e z invertidos)
        java.util.Arrays.fill(view, 0f)
        for (r in 0 until 3) {
            val sg = if (r == 0) 1f else -1f
            for (c in 0 until 3) view[c * 4 + r] = (rcw[r * 3 + c] * sg).toFloat()
            view[12 + r] = (tw[r] * sg).toFloat()
        }
        view[15] = 1f

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        applyModel()
        if (mode == "model") {
            if (placed) {
                handleGestures()
                drawModel()
            } else {
                gestures.clear()
                if (reticle) { setBoard(rx, ry, rpsi, false); drawReticle() }
            }
            taps.clear()
            return
        }
        gestures.clear()
        if (placed && adjusting) handleCorners() else cornerMoves.clear()
        if (placed) {
            setBoard(ox, oy, psi, true)
            drawBoard()
            while (true) {
                val t = taps.poll() ?: break
                act.sendTap(squareAt(t[0], t[1]))
            }
        } else {
            taps.clear()
            if (reticle) { setBoard(rx, ry, rpsi, false); drawReticle() }
        }
    }

    private fun applyModel() {
        pendingModel?.let { (g, name) ->
            pendingModel = null
            modelView?.release()
            modelView = null
            try {
                val mv = ModelView(g, name)
                mv.upload()
                modelView = mv; modelData = g; modelName = name
                val anims = JSONArray(); for (a in g.animations) anims.put(a.name)
                act.sendJs(JSONObject().put("type", "model").put("state", "ready").put("name", name)
                    .put("tris", g.triangles).put("verts", g.vertices).put("anims", anims).put("anim", mv.anim))
            } catch (e: Throwable) {
                act.sendJs(JSONObject().put("type", "model").put("state", "error").put("text", "Não consegui mostrar o modelo: " + (e.message ?: e.javaClass.simpleName)))
            }
        }
        pendingAnim?.let { a ->
            pendingAnim = null
            val mv = modelView ?: return@let
            if (a in mv.g.animations.indices) mv.anim = a else mv.stopAnim()
        }
    }

    private fun handleGestures() {
        var changed = false
        while (true) {
            val gst = gestures.poll() ?: break
            when (gst[0].toInt()) {
                0 -> { dragP0 = screenToFloor(gst[1], gst[2]); dragO0 = doubleArrayOf(ox, oy) }
                1 -> {
                    val p0 = dragP0 ?: continue
                    val p = screenToFloor(gst[1], gst[2]) ?: continue
                    ox = dragO0[0] + p[0] - p0[0]; oy = dragO0[1] + p[1] - p0[1]
                    changed = true
                }
                2 -> {
                    modelSize = (modelSize * gst[1]).coerceIn(0.03f, 5f)
                    psi -= gst[2]
                    changed = true
                    act.sendSize(modelSize)
                }
            }
        }
        if (changed) tracker.setBoard(ox, oy, psi)
    }

    private fun drawModel() {
        val mv = modelView ?: return
        mv.update()
        // espaço do "chão do modelo": metros, y para cima, origem no ponto do chão
        val c = cos(psi).toFloat(); val sn = sin(psi).toFloat()
        java.util.Arrays.fill(world, 0f)
        world[0] = c; world[1] = sn; world[6] = 1f; world[8] = sn; world[9] = -c
        world[12] = ox.toFloat(); world[13] = oy.toFloat(); world[15] = 1f
        Matrix.multiplyMM(boardM, 0, view, 0, world, 0)
        val ld = floatArrayOf(.35f, 1f, .45f)
        val ll = sqrt(ld[0] * ld[0] + ld[1] * ld[1] + ld[2] * ld[2]); for (i in 0 until 3) ld[i] /= ll
        Matrix.multiplyMV(lDir, 0, boardM, 0, floatArrayOf(ld[0], ld[1], ld[2], 0f), 0)
        Matrix.multiplyMV(up, 0, boardM, 0, floatArrayOf(0f, 1f, 0f, 0f), 0)
        val b = mv.g.bounds
        val sm = modelSize / mv.span
        // modelo -> chão do modelo
        val mb = FloatArray(16)
        Matrix.setIdentityM(mb, 0)
        Matrix.scaleM(mb, 0, sm, sm, sm)
        Matrix.translateM(mb, 0, -(b[0] + b[3]) / 2f, -b[1], -(b[2] + b[5]) / 2f)
        val hx = (b[3] - b[0]) * sm / 2; val hy = (b[4] - b[1]) * sm / 2; val hz = (b[5] - b[2]) * sm / 2
        val rad = sqrt(hx * hx + hy * hy + hz * hz)
        val ext = rad * 1.9f
        // luz: olha o centro do modelo vindo da direção da luz
        val lv = FloatArray(16); val lp = FloatArray(16); val lvp = FloatArray(16)
        Matrix.setLookAtM(lv, 0, ld[0] * rad * 3, hy + ld[1] * rad * 3, ld[2] * rad * 3, 0f, hy, 0f, 0f, 0f, 1f)
        Matrix.orthoM(lp, 0, -ext, ext, -ext, ext, rad * .5f, rad * 6f)
        Matrix.multiplyMM(lvp, 0, lp, 0, lv, 0)
        val lvpm = FloatArray(16); Matrix.multiplyMM(lvpm, 0, lvp, 0, mb, 0)
        val sh = shadow
        if (sh != null && floorProg !== flat) {
            sh.begin()
            mv.drawDepth(depthProg, lvpm)
            sh.end(vw, vh)
        }
        // sombra no chão
        if (sh != null) {
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        val fr = max(hx, hz) * 2.6f + .05f
        val fm = FloatArray(16); Matrix.setIdentityM(fm, 0); Matrix.translateM(fm, 0, 0f, .002f, 0f); Matrix.scaleM(fm, 0, fr * 2, 1f, fr * 2)
        val mvpB = FloatArray(16); Matrix.multiplyMM(mvpB, 0, proj, 0, boardM, 0)
        GLES20.glUseProgram(floorProg.id)
        GLES20.glUniformMatrix4fv(floorProg.uni("uMVPb"), 1, false, mvpB, 0)
        GLES20.glUniformMatrix4fv(floorProg.uni("uLVP"), 1, false, lvp, 0)
        GLES20.glUniformMatrix4fv(floorProg.uni("uModel"), 1, false, fm, 0)
        GLES20.glUniform1f(floorProg.uni("uBlob"), max(hx, hz) / fr)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sh?.tex ?: 0)
        GLES20.glUniform1i(floorProg.uni("tShadow"), 5)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        quad?.draw(floorProg.attr("aPos"), -1)
        GLES20.glDepthMask(true)
        } else {
            GLES20.glDepthMask(false)
            drawFlat(disc, local(0f, .002f, 0f, max(hx, hz) * 1.3f, 1f, max(hx, hz) * 1.3f), 0f, 0f, 0f, .2f)
            GLES20.glDepthMask(true)
        }
        // modelo
        val mvM = FloatArray(16); Matrix.multiplyMM(mvM, 0, boardM, 0, mb, 0)
        val mvp = FloatArray(16); Matrix.multiplyMM(mvp, 0, proj, 0, mvM, 0)
        mv.draw(texProg, mvM, mvp, lvpm, lDir, up, sh?.tex ?: 0)
    }

    /** Monta boardM: casas do tabuleiro (1 = uma casa, y = 0 no topo) -> câmera OpenGL. */
    private fun setBoard(x: Double, y: Double, ps: Double, lifted: Boolean) {
        val c = cos(ps).toFloat(); val sn = sin(ps).toFloat()
        java.util.Arrays.fill(world, 0f)
        // colunas: eixo x, eixo y (para cima), eixo z (para o jogador) do tabuleiro, no mundo
        world[0] = c; world[1] = sn; world[2] = 0f
        world[4] = 0f; world[5] = 0f; world[6] = 1f
        world[8] = sn; world[9] = -c; world[10] = 0f
        world[12] = x.toFloat(); world[13] = y.toFloat(); world[14] = 0f; world[15] = 1f
        Matrix.multiplyMM(tmp, 0, view, 0, world, 0)
        val u = sizeM / 8f
        Matrix.scaleM(tmp, 0, u, u, u)
        if (lifted) Matrix.translateM(tmp, 0, 0f, thickness, 0f) else Matrix.translateM(tmp, 0, 0f, .02f, 0f)
        System.arraycopy(tmp, 0, boardM, 0, 16)
        Matrix.multiplyMV(lDir, 0, boardM, 0, floatArrayOf(.35f, 1f, .45f, 0f), 0)
        Matrix.multiplyMV(up, 0, boardM, 0, floatArrayOf(0f, 1f, 0f, 0f), 0)
    }

    private fun applyPending() {
        var m: String? = null; var sc: String? = null
        synchronized(lock) { m = pendingModels; pendingModels = null; sc = pendingScene; pendingScene = null }
        m?.let { try { buildModels(it); lastModels = it } catch (e: Exception) { act.sendMessage("Não consegui montar as peças: " + e.message) } }
        sc?.let { try { applyScene(it) } catch (e: Exception) { } }
    }

    private fun arr3(a: JSONArray?, def: FloatArray): FloatArray =
        if (a == null || a.length() < 3) def else floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat())

    private fun buildModels(json: String) {
        val o = JSONObject(json)
        o.optJSONObject("colors")?.let { c ->
            colW = arr3(c.optJSONArray("w"), colW); colB = arr3(c.optJSONArray("b"), colB)
            colLight = arr3(c.optJSONArray("light"), colLight); colDark = arr3(c.optJSONArray("dark"), colDark)
            colFrame = arr3(c.optJSONArray("frame"), colFrame)
            c.optJSONObject("marks")?.let { mk ->
                for (k in mk.keys()) {
                    val a = mk.getJSONArray(k)
                    if (a.length() >= 4) markCol[k] = floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat())
                }
            }
        }
        o.optJSONObject("board")?.let { b ->
            frameSize = b.optDouble("frame", 9.0).toFloat(); thickness = b.optDouble("thickness", .35).toFloat()
        }
        val ps = o.getJSONObject("pieces")
        pieceMesh.values.forEach { it.release() }
        pieceMesh.clear()
        for (type in ps.keys()) {
            val mb = MeshBuilder()
            val prims = ps.getJSONArray(type)
            for (i in 0 until prims.length()) {
                val p = prims.getJSONObject(i)
                val at = arr3(p.optJSONArray("at"), floatArrayOf(0f, 0f, 0f))
                val ry = p.optDouble("ry", 0.0).toFloat()
                when (p.getString("k")) {
                    "lathe" -> mb.lathe(pts2(p.getJSONArray("p")), 40, ry, at)
                    "sphere" -> mb.sphere(p.getDouble("r").toFloat(), at)
                    "box" -> { val sz = p.getJSONArray("s"); mb.box(sz.getDouble(0).toFloat(), sz.getDouble(1).toFloat(), sz.getDouble(2).toFloat(), at, ry) }
                    "extrude" -> mb.extrude(pts2(p.getJSONArray("p")), p.getDouble("d").toFloat(), ry, at)
                }
            }
            pieceMesh[type] = mb.build()
        }
    }

    private fun pts2(a: JSONArray): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (i in 0 until a.length()) { val q = a.getJSONArray(i); out.add(floatArrayOf(q.getDouble(0).toFloat(), q.getDouble(1).toFloat())) }
        return out
    }

    private fun sqX(sq: String) = (sq[0] - 'a') - 3.5f
    private fun sqZ(sq: String) = 3.5f - (sq[1] - '1')

    private fun applyScene(json: String) {
        val o = JSONObject(json)
        val snap = o.optBoolean("snap", false)
        val arr = o.getJSONArray("pieces")
        val now = SystemClock.uptimeMillis()
        val seen = HashSet<Int>()
        if (snap) pieces.clear()
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            val id = p.getInt("id"); val t = p.getString("t"); val c = p.getString("c"); val sq = p.getString("sq")
            if (sq.length != 2) continue
            seen.add(id)
            val x = sqX(sq); val z = sqZ(sq)
            val cur = pieces[id]
            if (cur == null || cur.dying) {
                pieces[id] = P(id, t, c, x, z)
            } else if (cur.tx != x || cur.tz != z) {
                cur.fx = cur.x; cur.fz = cur.z; cur.tx = x; cur.tz = z; cur.t0 = now
                cur.dur = if (cur.t == "n") 520 else 420
                cur.hop = if (cur.t == "n") .9f else .25f
                if (t != cur.t) cur.nextType = t
            } else if (t != cur.t) cur.t = t
        }
        for (p in pieces.values) if (!seen.contains(p.id) && !p.dying) { p.dying = true; p.dieT0 = now }
        val mk = o.optJSONArray("marks")
        val list = ArrayList<Pair<String, String>>()
        if (mk != null) for (i in 0 until mk.length()) { val m = mk.getJSONObject(i); list.add(Pair(m.getString("sq"), m.getString("k"))) }
        marks = list
    }

    private fun animate() {
        val now = SystemClock.uptimeMillis()
        val it = pieces.values.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (p.dying) {
                val k = min(1f, (now - p.dieT0) / 260f)
                p.scale = 1f - k
                if (k >= 1f) it.remove()
                continue
            }
            if (p.dur > 0) {
                val k = min(1f, (now - p.t0).toFloat() / p.dur)
                val e = if (k < .5f) 2 * k * k else 1 - (-2 * k + 2) * (-2 * k + 2) / 2
                p.x = p.fx + (p.tx - p.fx) * e; p.z = p.fz + (p.tz - p.fz) * e
                p.y = sin(Math.PI.toFloat() * e) * p.hop
                if (k >= 1f) { p.dur = 0; p.y = 0f; p.x = p.tx; p.z = p.tz; p.nextType?.let { nt -> p.t = nt; p.nextType = null } }
            }
        }
    }

    private fun drawLit(mesh: Mesh?, m: FloatArray, color: FloatArray) {
        if (mesh == null) return
        GLES20.glUseProgram(lit.id)
        Matrix.multiplyMM(mvp, 0, proj, 0, m, 0)
        GLES20.glUniformMatrix4fv(lit.uni("uMVP"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(lit.uni("uModel"), 1, false, m, 0)
        GLES20.glUniform3f(lit.uni("uColor"), color[0], color[1], color[2])
        GLES20.glUniform1f(lit.uni("uLight"), 1f)
        GLES20.glUniform3f(lit.uni("uCam"), 0f, 0f, 0f)
        GLES20.glUniform3f(lit.uni("uL"), lDir[0], lDir[1], lDir[2])
        GLES20.glUniform3f(lit.uni("uUp"), up[0], up[1], up[2])
        mesh.draw(lit.attr("aPos"), lit.attr("aNor"))
    }

    private fun drawFlat(mesh: Mesh?, m: FloatArray, r: Float, g: Float, b: Float, a: Float) {
        if (mesh == null) return
        GLES20.glUseProgram(flat.id)
        Matrix.multiplyMM(mvp, 0, proj, 0, m, 0)
        GLES20.glUniformMatrix4fv(flat.uni("uMVP"), 1, false, mvp, 0)
        GLES20.glUniform4f(flat.uni("uColor"), r, g, b, a)
        mesh.draw(flat.attr("aPos"), -1)
    }

    private fun local(x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float, ryDeg: Float = 0f): FloatArray {
        Matrix.setIdentityM(tmp, 0)
        Matrix.translateM(tmp, 0, x, y, z)
        if (ryDeg != 0f) Matrix.rotateM(tmp, 0, ryDeg, 0f, 1f, 0f)
        Matrix.scaleM(tmp, 0, sx, sy, sz)
        Matrix.multiplyMM(model, 0, boardM, 0, tmp, 0)
        return model
    }

    private fun drawReticle() {
        GLES20.glDepthMask(false)
        val h = frameSize / 2f; val w = .08f
        drawFlat(quad, local(0f, 0f, 0f, frameSize, 1f, frameSize), 1f, 1f, 1f, .12f)
        drawFlat(quad, local(0f, 0f, -h, frameSize, 1f, w), 1f, 1f, 1f, .9f)
        drawFlat(quad, local(0f, 0f, h, frameSize, 1f, w), 1f, 1f, 1f, .9f)
        drawFlat(quad, local(-h, 0f, 0f, w, 1f, frameSize), 1f, 1f, 1f, .9f)
        drawFlat(quad, local(h, 0f, 0f, w, 1f, frameSize), 1f, 1f, 1f, .9f)
        drawFlat(reticleRing, local(0f, 0f, 0f, .45f, 1f, .45f), 1f, 1f, 1f, .95f)
        GLES20.glDepthMask(true)
    }

    private fun drawBoard() {
        animate()
        GLES20.glDepthMask(false)
        val floorY = -thickness + .004f
        drawFlat(quad, local(0f, floorY, 0f, frameSize + 1.4f, 1f, frameSize + 1.4f), 0f, 0f, 0f, .10f)
        drawFlat(quad, local(0f, floorY, 0f, frameSize + .7f, 1f, frameSize + .7f), 0f, 0f, 0f, .14f)
        drawFlat(quad, local(0f, floorY, 0f, frameSize + .15f, 1f, frameSize + .15f), 0f, 0f, 0f, .22f)
        GLES20.glDepthMask(true)

        drawLit(cube, local(0f, -thickness / 2f, 0f, frameSize, thickness, frameSize), colFrame)
        for (r in 0 until 8) for (f in 0 until 8) {
            val c = if ((r + f) % 2 == 0) colDark else colLight
            drawLit(quad, local(f - 3.5f, .003f, 3.5f - r, 1f, 1f, 1f), c)
        }

        GLES20.glDepthMask(false)
        for ((sq, k) in marks) {
            if (sq.length != 2) continue
            val col = markCol[k] ?: continue
            val x = sqX(sq); val z = sqZ(sq)
            when (k) {
                "dot" -> drawFlat(disc, local(x, .008f, z, .17f, 1f, .17f), col[0], col[1], col[2], col[3])
                "ring" -> drawFlat(ring, local(x, .008f, z, .46f, 1f, .46f), col[0], col[1], col[2], col[3])
                else -> drawFlat(quad, local(x, .006f, z, 1f, 1f, 1f), col[0], col[1], col[2], col[3])
            }
        }
        for (p in pieces.values) {
            val sh = .42f * p.scale / (1f + p.y)
            drawFlat(disc, local(p.x, .01f, p.z, sh, 1f, sh), 0f, 0f, 0f, .28f)
        }
        GLES20.glDepthMask(true)

        for (p in pieces.values) {
            val mesh = pieceMesh[p.t] ?: continue
            val s = max(.001f, p.scale)
            drawLit(mesh, local(p.x, p.y, p.z, s, s, s, if (p.c == "b") 180f else 0f), if (p.c == "w") colW else colB)
        }
    }

    /** Toque na tela -> casa do tabuleiro (ou null). */
    private fun squareAt(nx: Float, ny: Float): String? {
        val m = FloatArray(16); val inv = FloatArray(16)
        Matrix.multiplyMM(m, 0, proj, 0, boardM, 0)
        if (!Matrix.invertM(inv, 0, m, 0)) return null
        val x = nx * 2f - 1f; val y = 1f - ny * 2f
        val a = FloatArray(4); val b = FloatArray(4)
        Matrix.multiplyMV(a, 0, inv, 0, floatArrayOf(x, y, -1f, 1f), 0)
        Matrix.multiplyMV(b, 0, inv, 0, floatArrayOf(x, y, 1f, 1f), 0)
        for (i in 0 until 3) { a[i] /= a[3]; b[i] /= b[3] }
        val dy = b[1] - a[1]
        if (abs(dy) < 1e-6f) return null
        val t = -a[1] / dy
        if (t < 0f || t > 1f) return null
        val lx = a[0] + (b[0] - a[0]) * t
        val lz = a[2] + (b[2] - a[2]) * t
        if (lx <= -4f || lx >= 4f || lz <= -4f || lz >= 4f) return null
        val f = floor(lx + 4f).toInt(); val r = floor(4f - lz).toInt()
        if (f !in 0..7 || r !in 0..7) return null
        return "" + ('a' + f) + ('1' + r)
    }
}
