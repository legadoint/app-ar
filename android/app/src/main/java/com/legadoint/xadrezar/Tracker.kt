package com.legadoint.xadrezar

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point
import org.opencv.core.Point3
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.DetectorParameters
import org.opencv.objdetect.Objdetect
import org.opencv.video.Video
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.tan

/**
 * Rastreamento sem ARCore.
 * - O giroscópio dá para onde o celular aponta (e onde fica o "para baixo").
 * - Ao colocar o tabuleiro, o app pega os detalhes do piso naquele trecho
 *   (riscos, juntas, manchas) e calcula onde cada um está no chão,
 *   supondo o celular a ALTURA metros do piso.
 * - Quadro a quadro, segue esses detalhes pela câmera e calcula quanto o
 *   celular andou. Assim o tabuleiro fica no mesmo lugar do piso.
 * - Em piso liso, sem detalhes, sobra só o giroscópio (o tabuleiro gira
 *   certo, mas acompanha você se andar).
 */
class Tracker(private val act: MainActivity) : ImageAnalysis.Analyzer, SensorEventListener {

    companion object {
        const val ALTURA = 1.3          // altura suposta do celular até o chão, em metros
        const val MAX_DIST = 6.0        // ignora pontos do chão mais longe que isso
        const val MIN_START = 25        // pontos mínimos para seguir o piso
        const val TARGET = 160          // quantos pontos tentar manter
    }

    /* ---------- folha com códigos (opcional) ---------- */
    // folha A4 com 6 códigos ArUco 4x4 (ids 0 a 5), 2 colunas x 3 linhas, 8 cm cada, 1,2 cm entre eles.
    // Mundo = folha: centro no meio dela, x para a direita, y para o topo da folha, z para cima.
    private val markSize = 0.08
    private val markGap = 0.012
    private val aruco: ArucoDetector by lazy {
        val p = DetectorParameters()
        p.set_cornerRefinementMethod(Objdetect.CORNER_REFINE_SUBPIX)
        ArucoDetector(Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50), p)
    }
    private var markerWorld = false

    private fun markCorners(i: Int): List<Point3> {
        val r = i / 2; val c = i % 2
        val x = (c - 0.5) * (markSize + markGap); val y = (1 - r) * (markSize + markGap); val h = markSize / 2
        return listOf(Point3(x - h, y + h, 0.0), Point3(x + h, y + h, 0.0), Point3(x + h, y - h, 0.0), Point3(x - h, y - h, 0.0))
    }

    /** Pose da câmera pela folha: (rotação câmera->mundo, posição) ou null. */
    private fun markerPose(fx: Double, fy: Double, cx: Double, cy: Double): Pair<DoubleArray, DoubleArray>? {
        val corners = ArrayList<Mat>(); val ids = Mat()
        try { aruco.detectMarkers(gray, corners, ids) } catch (e: Exception) { return null }
        if (ids.empty()) return null
        val o = ArrayList<Point3>(); val p = ArrayList<Point>()
        for (k in 0 until ids.rows()) {
            val id = ids.get(k, 0)[0].toInt()
            if (id !in 0..5 || k >= corners.size) continue
            val cm = corners[k]
            if (cm.cols() < 4) continue
            o.addAll(markCorners(id))
            for (j in 0 until 4) { val v = cm.get(0, j); p.add(Point(v[0], v[1])) }
        }
        corners.forEach { it.release() }; ids.release()
        if (o.size < 4) return null
        val K = Mat(3, 3, CvType.CV_64F); K.put(0, 0, fx, 0.0, cx, 0.0, fy, cy, 0.0, 0.0, 1.0)
        val rvec = Mat(); val tvec = Mat()
        val ok = try {
            Calib3d.solvePnP(MatOfPoint3f(*o.toTypedArray()), MatOfPoint2f(*p.toTypedArray()), K, MatOfDouble(), rvec, tvec, false, Calib3d.SOLVEPNP_IPPE)
        } catch (e: Exception) { false }
        if (!ok) return null
        val rmat = Mat(); Calib3d.Rodrigues(rvec, rmat)
        val rcw = DoubleArray(9); rmat.get(0, 0, rcw)
        val tv = DoubleArray(3); tvec.get(0, 0, tv)
        val rwc = M3.tr(rcw)
        val c = M3.mv(rwc, tv).map { -it }.toDoubleArray()
        if (c[2] < 0.05 || c[2] > 5.0) return null
        return Pair(rwc, c)
    }

    /* ---------- giroscópio ---------- */
    @Volatile private var rotVec: FloatArray? = null
    private val rm = FloatArray(9)

    override fun onSensorChanged(e: SensorEvent) { rotVec = e.values.copyOf() }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    /** Rotação câmera -> mundo (mundo: z para cima). Câmera no padrão OpenCV. */
    private fun gyroRwc(): DoubleArray? {
        val v = rotVec ?: return null
        SensorManager.getRotationMatrixFromVector(rm, v)
        // celular de pé: câmera x = celular x, câmera y = -celular y, câmera z = -celular z
        return doubleArrayOf(
            rm[0].toDouble(), -rm[1].toDouble(), -rm[2].toDouble(),
            rm[3].toDouble(), -rm[4].toDouble(), -rm[5].toDouble(),
            rm[6].toDouble(), -rm[7].toDouble(), -rm[8].toDouble()
        )
    }

    /* ---------- lente ---------- */
    @Volatile var focalRatio = 0.5 / tan(Math.toRadians(33.0))   // foco / largura do sensor

    /* ---------- pedidos que vêm da tela ---------- */
    @Volatile private var placeReq = false
    @Volatile private var unplaceReq = false
    @Volatile var canPlace = false
        private set

    fun requestPlace(): Boolean { if (!canPlace) return false; placeReq = true; return true }
    fun requestUnplace() { unplaceReq = true }

    @Volatile private var boardReq: DoubleArray? = null
    /** Novo lugar do tabuleiro no chão (ajuste dos cantos com os dedos). */
    fun setBoard(x: Double, y: Double, ps: Double) { boardReq = doubleArrayOf(x, y, ps) }

    /* ---------- saída para o desenho ---------- */
    class Out {
        var buf: ByteBuffer? = null
        var w = 0; var h = 0
        var fx = 0.0; var fy = 0.0; var cx = 0.0; var cy = 0.0
        val rcw = DoubleArray(9)
        val t = DoubleArray(3)
        var placed = false
        var ox = 0.0; var oy = 0.0; var psi = 0.0
        var reticle = false
        var rx = 0.0; var ry = 0.0; var rpsi = 0.0
        var seq = 0L
    }

    val lock = Any()
    private var front = Out()
    private var back = Out()
    private var seq = 0L

    /** Chamado pelo desenho: usa o quadro mais novo enquanto segura a trava. */
    fun <T> withLatest(block: (Out) -> T): T = synchronized(lock) { block(front) }

    /* ---------- estado do rastreamento ---------- */
    private var raw = ByteArray(0)
    private var rawMat: Mat? = null
    private val rgba = Mat()
    private val gray = Mat()
    private val small = Mat()
    private var prev: Mat? = null

    private var placed = false
    private var mode = "none"          // "visual" | "gyro"
    private var rOff = M3.eye()        // correção que a câmera faz no giroscópio
    private var cPos = doubleArrayOf(0.0, 0.0, ALTURA)
    private var gyroPrev: DoubleArray? = null
    private var ox = 0.0; private var oy = 0.0; private var psi = 0.0
    private var pts2 = ArrayList<Point>()
    private var pts3 = ArrayList<Point3>()
    private var lost = 0
    private var frameNo = 0L

    override fun analyze(img: ImageProxy) {
        try { process(img) } catch (e: Throwable) { } finally { img.close() }
    }

    private fun process(img: ImageProxy) {
        frameNo++
        val w = img.width; val h = img.height
        val p = img.planes[0]
        val src = p.buffer; val stride = p.rowStride
        if (raw.size != w * h * 4) raw = ByteArray(w * h * 4)
        src.rewind()
        if (stride == w * 4) src.get(raw, 0, w * h * 4)
        else for (r in 0 until h) { src.position(r * stride); src.get(raw, r * w * 4, w * 4) }
        val rm0 = rawMat?.takeIf { it.cols() == w && it.rows() == h } ?: Mat(h, w, CvType.CV_8UC4).also { rawMat = it }
        rm0.put(0, 0, raw)
        when (img.imageInfo.rotationDegrees) {
            90 -> Core.rotate(rm0, rgba, Core.ROTATE_90_CLOCKWISE)
            180 -> Core.rotate(rm0, rgba, Core.ROTATE_180)
            270 -> Core.rotate(rm0, rgba, Core.ROTATE_90_COUNTERCLOCKWISE)
            else -> rm0.copyTo(rgba)
        }
        val W = rgba.cols(); val H = rgba.rows()
        // foco em pixels: a largura do quadro deitado corresponde à largura do sensor
        val f = focalRatio * max(w, h)
        val fx = f; val fy = f; val cx = W / 2.0; val cy = H / 2.0

        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.resize(gray, small, Size(W / 2.0, H / 2.0), 0.0, 0.0, Imgproc.INTER_AREA)
        val sfx = fx / 2; val sfy = fy / 2; val scx = cx / 2; val scy = cy / 2

        val g = gyroRwc()
        if (g == null) {
            act.sendState("nosensor", "")
            publish(W, H, fx, fy, cx, cy, M3.eye(), cPos, false)
            return
        }

        if (unplaceReq) {
            unplaceReq = false
            placed = false; mode = "none"; pts2.clear(); pts3.clear(); rOff = M3.eye(); markerWorld = false
        }

        val mp = markerPose(fx, fy, cx, cy)
        if (!placed && mp != null) {
            // achou a folha: o tabuleiro vai para cima dela
            markerWorld = true; placed = true; placeReq = false
            rOff = M3.mul(mp.first, M3.tr(g)); cPos = mp.second.copyOf(); gyroPrev = g
            ox = 0.0; oy = 0.0; psi = 0.0
            pts2.clear(); pts3.clear()
            addFeatures(mp.first, cPos, sfx, sfy, scx, scy)
            mode = if (pts2.size >= MIN_START) "visual" else "gyro"
            lost = 0
            prev?.release(); prev = small.clone()
            act.sendState("placed", "marker")
            publishFull(W, H, fx, fy, cx, cy, mp.first, cPos, false, 0.0, 0.0, 0.0)
            return
        }

        if (!placed) {
            cPos = doubleArrayOf(0.0, 0.0, ALTURA)
            val hit = floorHit(g, cPos, scx, scy, sfx, sfy, scx, scy)
            canPlace = hit != null
            var rx = 0.0; var ry = 0.0; var rpsi = 0.0
            if (hit != null) { rx = hit[0]; ry = hit[1]; rpsi = facing(rx, ry, cPos) }
            if (placeReq && hit != null) {
                placeReq = false
                placed = true; rOff = M3.eye(); gyroPrev = g
                ox = rx; oy = ry; psi = rpsi
                pts2.clear(); pts3.clear()
                addFeatures(g, cPos, sfx, sfy, scx, scy)
                mode = if (pts2.size >= MIN_START) "visual" else "gyro"
                lost = 0
                prev = small.clone()
            } else placeReq = false
            act.sendState(if (hit != null) "found" else "searching", "")
            publishFull(W, H, fx, fy, cx, cy, g, cPos, hit != null, rx, ry, rpsi)
            return
        }

        boardReq?.let { b -> boardReq = null; ox = b[0]; oy = b[1]; psi = b[2] }
        // ---- já colocado: seguir o piso ----
        // previsão: rotação da câmera = correção * giroscópio
        val rPred = M3.mul(rOff, g)
        var quality = if (mode == "gyro") "gyro" else "weak"
        val pv = prev
        if (mode == "visual" && pv != null && pts2.size >= 8) {
            val a = MatOfPoint2f(*pts2.toTypedArray())
            val b = MatOfPoint2f()
            val st = MatOfByte(); val er = MatOfFloat()
            val win = Size(21.0, 21.0)
            val crit = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 20, 0.03)
            Video.calcOpticalFlowPyrLK(pv, small, a, b, st, er, win, 3, crit, 0, 1e-4)
            val back2 = MatOfPoint2f(); val st2 = MatOfByte(); val er2 = MatOfFloat()
            Video.calcOpticalFlowPyrLK(small, pv, b, back2, st2, er2, win, 3, crit, 0, 1e-4)
            val pa = a.toArray(); val pb = b.toArray(); val pr = back2.toArray()
            val s1 = st.toArray(); val s2 = st2.toArray()
            val k2 = ArrayList<Point>(); val k3 = ArrayList<Point3>()
            for (i in pb.indices) {
                if (s1[i].toInt() == 0 || s2[i].toInt() == 0) continue
                if (hypot(pr[i].x - pa[i].x, pr[i].y - pa[i].y) > 1.0) continue
                if (pb[i].x < 2 || pb[i].y < 2 || pb[i].x > small.cols() - 3 || pb[i].y > small.rows() - 3) continue
                k2.add(pb[i]); k3.add(pts3[i])
            }
            pts2 = k2; pts3 = k3
            if (pts2.size >= 10) {
                val rcwPred = M3.tr(rPred)
                val tPred = M3.mv(rcwPred, cPos).map { -it }.toDoubleArray()
                val rvec = Mat(3, 1, CvType.CV_64F); val tvec = Mat(3, 1, CvType.CV_64F)
                val rmat = Mat(3, 3, CvType.CV_64F); rmat.put(0, 0, *rcwPred)
                Calib3d.Rodrigues(rmat, rvec)
                tvec.put(0, 0, *tPred)
                val K = Mat(3, 3, CvType.CV_64F); K.put(0, 0, sfx, 0.0, scx, 0.0, sfy, scy, 0.0, 0.0, 1.0)
                val inl = Mat()
                val ok = try {
                    Calib3d.solvePnPRansac(
                        MatOfPoint3f(*pts3.toTypedArray()), MatOfPoint2f(*pts2.toTypedArray()), K, MatOfDouble(),
                        rvec, tvec, true, 60, 2.5f, 0.99, inl, Calib3d.SOLVEPNP_ITERATIVE
                    )
                } catch (e: Exception) { false }
                if (ok && inl.rows() >= 10) {
                    Calib3d.Rodrigues(rvec, rmat)
                    val rcw = DoubleArray(9); rmat.get(0, 0, rcw)
                    val tv = DoubleArray(3); tvec.get(0, 0, tv)
                    val rwc = M3.tr(rcw)
                    val c = M3.mv(rwc, tv).map { -it }.toDoubleArray()
                    val jump = hypot(hypot(c[0] - cPos[0], c[1] - cPos[1]), c[2] - cPos[2])
                    val rotErr = M3.angle(rPred, rwc)
                    if (c[2] > 0.15 && c[2] < 3.0 && jump < 0.5 && rotErr < Math.toRadians(20.0)) {
                        rOff = M3.slerp(rOff, M3.mul(rwc, M3.tr(g)), 0.85)
                        for (i in 0 until 3) cPos[i] += (c[i] - cPos[i]) * 0.85
                        val idx = IntArray(inl.rows()); inl.get(0, 0, idx)
                        val n2 = ArrayList<Point>(); val n3 = ArrayList<Point3>()
                        for (i in idx) if (i in pts2.indices) { n2.add(pts2[i]); n3.add(pts3[i]) }
                        pts2 = n2; pts3 = n3
                        quality = if (idx.size >= 25) "good" else "weak"
                        lost = 0
                    } else lost++
                } else lost++
            } else lost++
        }
        if (mp != null && markerWorld) {
            // a folha está na tela: ela manda na posição
            rOff = M3.slerp(rOff, M3.mul(mp.first, M3.tr(g)), 0.7)
            for (i in 0 until 3) cPos[i] += (mp.second[i] - cPos[i]) * 0.7
            quality = "marker"; lost = 0
            if (mode == "gyro") mode = "visual"
        }
        val rNow = M3.mul(rOff, g)
        if (mode == "visual") {
            if ((quality == "good" || quality == "marker") && pts2.size < TARGET * 2 / 3 && frameNo % 3 == 0L) addFeatures(rNow, cPos, sfx, sfy, scx, scy)
            if (lost > 20) {
                // perdeu o piso: recomeça a partir de onde estava
                pts2.clear(); pts3.clear()
                addFeatures(rNow, cPos, sfx, sfy, scx, scy)
                lost = 0
                if (pts2.size < MIN_START) mode = "gyro"
            }
        } else if (frameNo % 15 == 0L) {
            pts2.clear(); pts3.clear()
            addFeatures(rNow, cPos, sfx, sfy, scx, scy)
            if (pts2.size >= MIN_START) { mode = "visual"; lost = 0 }
        }
        if (mode == "gyro" && quality != "marker") quality = "gyro"
        gyroPrev = g
        prev?.release()
        prev = small.clone()
        act.sendState("placed", quality)
        publishFull(W, H, fx, fy, cx, cy, rNow, cPos, false, 0.0, 0.0, 0.0)
    }

    /** Ponto do chão (z = 0) visto no pixel (u, v), ou null se não bate no chão por perto. */
    private fun floorHit(rwc: DoubleArray, c: DoubleArray, u: Double, v: Double, fx: Double, fy: Double, cx: Double, cy: Double): DoubleArray? {
        val dc = doubleArrayOf((u - cx) / fx, (v - cy) / fy, 1.0)
        val dw = M3.mv(rwc, dc)
        val n = M3.norm(dw)
        if (dw[2] > -0.25 * n) return null           // precisa apontar para baixo
        val s = -c[2] / dw[2]
        if (s * n > MAX_DIST) return null
        return doubleArrayOf(c[0] + s * dw[0], c[1] + s * dw[1], 0.0)
    }

    private fun facing(x: Double, y: Double, c: DoubleArray): Double {
        var dx = c[0] - x; var dy = c[1] - y
        val l = hypot(dx, dy)
        if (l < 1e-6) { dx = 0.0; dy = -1.0 } else { dx /= l; dy /= l }
        return atan2(dx, -dy)
    }

    /** Procura detalhes novos no piso e calcula onde cada um fica no chão. */
    private fun addFeatures(rwc: DoubleArray, c: DoubleArray, fx: Double, fy: Double, cx: Double, cy: Double) {
        val need = TARGET - pts2.size
        if (need <= 10) return
        val mask = Mat(small.rows(), small.cols(), CvType.CV_8UC1, Scalar(255.0))
        for (q in pts2) Imgproc.circle(mask, q, 9, Scalar(0.0), -1)
        val corners = MatOfPoint()
        Imgproc.goodFeaturesToTrack(small, corners, need, 0.01, 9.0, mask, 3, false, 0.04)
        val arr = corners.toArray()
        if (arr.isEmpty()) return
        val f2 = MatOfPoint2f(*arr.map { Point(it.x, it.y) }.toTypedArray())
        try {
            Imgproc.cornerSubPix(small, f2, Size(5.0, 5.0), Size(-1.0, -1.0), TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 20, 0.03))
        } catch (e: Exception) { }
        for (q in f2.toArray()) {
            val hit = floorHit(rwc, c, q.x, q.y, fx, fy, cx, cy) ?: continue
            pts2.add(q); pts3.add(Point3(hit[0], hit[1], 0.0))
        }
        mask.release()
    }

    private fun publish(W: Int, H: Int, fx: Double, fy: Double, cx: Double, cy: Double, rwc: DoubleArray, c: DoubleArray, ret: Boolean) =
        publishFull(W, H, fx, fy, cx, cy, rwc, c, ret, 0.0, 0.0, 0.0)

    private fun publishFull(
        W: Int, H: Int, fx: Double, fy: Double, cx: Double, cy: Double,
        rwc: DoubleArray, c: DoubleArray, ret: Boolean, rx: Double, ry: Double, rpsi: Double
    ) {
        val o = back
        val n = W * H * 4
        if (o.buf == null || o.buf!!.capacity() != n) o.buf = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder())
        if (raw.size < n) raw = ByteArray(n)
        rgba.get(0, 0, raw)
        o.buf!!.position(0); o.buf!!.put(raw, 0, n); o.buf!!.position(0)
        o.w = W; o.h = H; o.fx = fx; o.fy = fy; o.cx = cx; o.cy = cy
        val rcw = M3.tr(rwc)
        System.arraycopy(rcw, 0, o.rcw, 0, 9)
        val t = M3.mv(rcw, c)
        for (i in 0 until 3) o.t[i] = -t[i]
        o.placed = placed; o.ox = ox; o.oy = oy; o.psi = psi
        o.reticle = ret; o.rx = rx; o.ry = ry; o.rpsi = rpsi
        synchronized(lock) {
            seq++
            o.seq = seq
            back = front
            front = o
        }
    }
}
