package com.legadoint.xadrezar

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import com.google.ar.core.Anchor
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.LightEstimate
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class ArRenderer(private val act: MainActivity) : GLSurfaceView.Renderer {

    @Volatile var session: Session? = null
    @Volatile var sizeM = 1f
    @Volatile private var hasReticle = false
    @Volatile private var placeRequested = false
    @Volatile private var unplaceRequested = false
    private val taps = ConcurrentLinkedQueue<FloatArray>()

    private val lock = Any()
    private var pendingModels: String? = null
    private var pendingScene: String? = null
    private var lastModels: String? = null

    private lateinit var bg: Background
    private lateinit var lit: Program
    private lateinit var flat: Program
    private var textureFor: Session? = null
    private var vw = 1
    private var vh = 1
    private var geometryChanged = true

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val mvp = FloatArray(16)
    private val model = FloatArray(16)
    private val boardM = FloatArray(16)
    private val tmp = FloatArray(16)
    private val camPos = FloatArray(3)
    private var light = 1f

    private val pieceMesh = HashMap<String, Mesh>()
    private var cube: Mesh? = null
    private var quad: Mesh? = null
    private var disc: Mesh? = null
    private var ring: Mesh? = null
    private var reticleRing: Mesh? = null

    // cores (o arquivo models.js manda as definitivas)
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

    private var anchor: Anchor? = null
    private var yaw = 0f
    private var reported = ""

    private class P(val id: Int, var t: String, val c: String, var x: Float, var z: Float) {
        var fx = x; var fz = z; var tx = x; var tz = z
        var t0 = 0L; var dur = 0L; var hop = 0f; var y = 0f
        var nextType: String? = null
        var dying = false; var dieT0 = 0L; var scale = 1f
    }
    private val pieces = LinkedHashMap<Int, P>()
    private var marks = ArrayList<Pair<String, String>>()

    /* ---------- chamadas que vêm da página ---------- */
    fun postModels(json: String) = synchronized(lock) { pendingModels = json }
    fun postScene(json: String) = synchronized(lock) { pendingScene = json }
    fun requestPlace(): Boolean { if (!hasReticle) return false; placeRequested = true; return true }
    fun requestUnplace() { unplaceRequested = true }
    fun queueTap(x: Float, y: Float) { taps.add(floatArrayOf(x, y)) }
    fun resendState() { reported = "" }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        bg = Background()
        lit = Program(LIT_VS, LIT_FS)
        flat = Program(FLAT_VS, FLAT_FS)
        cube = MeshBuilder().box(1f, 1f, 1f, floatArrayOf(0f, 0f, 0f)).build()
        quad = MeshBuilder().quad().build()
        disc = MeshBuilder().ring(0f).build()
        ring = MeshBuilder().ring(.78f).build()
        reticleRing = MeshBuilder().ring(.7f).build()
        textureFor = null
        pieceMesh.clear()
        synchronized(lock) { if (pendingModels == null) pendingModels = lastModels }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        vw = width; vh = height; geometryChanged = true
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        if (textureFor !== s) { s.setCameraTextureName(bg.texture); textureFor = s; geometryChanged = true }
        if (geometryChanged) { s.setDisplayGeometry(act.displayRotation(), vw, vh); geometryChanged = false }
        val frame: Frame = try { s.update() } catch (e: Exception) { return }
        if (frame.hasDisplayGeometryChanged()) {
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, bg.ndcBuffer(), Coordinates2d.TEXTURE_NORMALIZED, bg.tex)
        }
        if (frame.timestamp == 0L) return
        bg.draw()
        applyPending()

        val cam = frame.camera
        if (cam.trackingState != TrackingState.TRACKING) {
            if (anchor == null) { hasReticle = false; report("searching") }
            taps.clear()
            return
        }
        cam.getProjectionMatrix(proj, 0, 0.03f, 60f)
        cam.getViewMatrix(view, 0)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        val cp = cam.pose
        camPos[0] = cp.tx(); camPos[1] = cp.ty(); camPos[2] = cp.tz()
        val le = frame.lightEstimate
        if (le.state == LightEstimate.State.VALID) {
            light = light * .9f + (min(1.35f, max(.55f, .45f + le.pixelIntensity * 1.3f))) * .1f
        }

        if (unplaceRequested) {
            unplaceRequested = false
            anchor?.detach(); anchor = null
        }

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        if (anchor == null) {
            val hit = centerHit(frame)
            hasReticle = hit != null
            if (placeRequested) {
                placeRequested = false
                if (hit != null) {
                    anchor = try { hit.createAnchor() } catch (e: Exception) { null }
                    anchor?.let { a ->
                        val ap = a.pose
                        yaw = atan2(camPos[0] - ap.tx(), camPos[2] - ap.tz())
                    }
                }
            }
            if (anchor == null) {
                report(if (hit != null) "found" else "searching")
                if (hit != null) drawReticle(hit.hitPose)
            }
        }
        val a = anchor
        if (a != null) {
            report("placed")
            if (a.trackingState == TrackingState.TRACKING) {
                drawBoard(a.pose)
                while (true) {
                    val t = taps.poll() ?: break
                    act.sendTap(squareAt(t[0], t[1], a.pose))
                }
            }
        } else taps.clear()
    }

    private fun report(state: String) {
        if (state == reported) return
        reported = state
        act.sendJs(JSONObject().put("type", "tracking").put("state", state))
    }

    private fun centerHit(frame: Frame): HitResult? {
        val hits = try { frame.hitTest(vw / 2f, vh / 2f) } catch (e: Exception) { return null }
        for (h in hits) {
            val t = h.trackable
            if (t is Plane && t.type == Plane.Type.HORIZONTAL_UPWARD_FACING && t.isPoseInPolygon(h.hitPose)) return h
        }
        return null
    }

    /* ---------- dados vindos da página ---------- */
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

    /* ---------- desenho ---------- */
    private fun drawLit(mesh: Mesh?, m: FloatArray, color: FloatArray) {
        if (mesh == null) return
        GLES20.glUseProgram(lit.id)
        Matrix.multiplyMM(mvp, 0, vp, 0, m, 0)
        GLES20.glUniformMatrix4fv(lit.uni("uMVP"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(lit.uni("uModel"), 1, false, m, 0)
        GLES20.glUniform3f(lit.uni("uColor"), color[0], color[1], color[2])
        GLES20.glUniform1f(lit.uni("uLight"), light)
        GLES20.glUniform3f(lit.uni("uCam"), camPos[0], camPos[1], camPos[2])
        mesh.draw(lit.attr("aPos"), lit.attr("aNor"))
    }

    private fun drawFlat(mesh: Mesh?, m: FloatArray, r: Float, g: Float, b: Float, a: Float) {
        if (mesh == null) return
        GLES20.glUseProgram(flat.id)
        Matrix.multiplyMM(mvp, 0, vp, 0, m, 0)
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

    private fun drawReticle(pose: Pose) {
        val u = sizeM / 8f
        val ry = Math.toDegrees(atan2((camPos[0] - pose.tx()).toDouble(), (camPos[2] - pose.tz()).toDouble())).toFloat()
        Matrix.setIdentityM(boardM, 0)
        Matrix.translateM(boardM, 0, pose.tx(), pose.ty() + .002f, pose.tz())
        Matrix.rotateM(boardM, 0, ry, 0f, 1f, 0f)
        Matrix.scaleM(boardM, 0, u, u, u)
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

    private fun drawBoard(pose: Pose) {
        animate()
        val u = sizeM / 8f
        Matrix.setIdentityM(boardM, 0)
        Matrix.translateM(boardM, 0, pose.tx(), pose.ty(), pose.tz())
        Matrix.rotateM(boardM, 0, Math.toDegrees(yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.scaleM(boardM, 0, u, u, u)
        Matrix.translateM(boardM, 0, 0f, thickness, 0f)

        // sombra no chão, para o tabuleiro parecer apoiado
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

    /** Converte um toque na tela na casa do tabuleiro (ou null). */
    private fun squareAt(nx: Float, ny: Float, pose: Pose): String? {
        val inv = FloatArray(16)
        if (!Matrix.invertM(inv, 0, vp, 0)) return null
        val x = nx * 2f - 1f; val y = 1f - ny * 2f
        val near = FloatArray(4); val far = FloatArray(4)
        Matrix.multiplyMV(near, 0, inv, 0, floatArrayOf(x, y, -1f, 1f), 0)
        Matrix.multiplyMV(far, 0, inv, 0, floatArrayOf(x, y, 1f, 1f), 0)
        for (i in 0 until 3) { near[i] /= near[3]; far[i] /= far[3] }
        val u = sizeM / 8f
        val planeY = pose.ty() + thickness * u
        val dy = far[1] - near[1]
        if (kotlin.math.abs(dy) < 1e-6f) return null
        val t = (planeY - near[1]) / dy
        if (t < 0f) return null
        val px = near[0] + (far[0] - near[0]) * t
        val pz = near[2] + (far[2] - near[2]) * t
        val dx = px - pose.tx(); val dz = pz - pose.tz()
        val c = cos(yaw); val s = sin(yaw)
        val lx = (dx * c - dz * s) / u
        val lz = (dx * s + dz * c) / u
        if (lx <= -4f || lx >= 4f || lz <= -4f || lz >= 4f) return null
        val f = floor(lx + 4f).toInt(); val r = floor(4f - lz).toInt()
        if (f !in 0..7 || r !in 0..7) return null
        return "" + ('a' + f) + ('1' + r)
    }
}
