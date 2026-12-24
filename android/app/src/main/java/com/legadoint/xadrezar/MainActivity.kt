package com.legadoint.xadrezar

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.OpenCVLoader
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var gl: GLSurfaceView
    private lateinit var web: WebView
    private lateinit var loading: TextView
    private lateinit var tracker: Tracker
    private lateinit var renderer: BoardRenderer
    private lateinit var speech: Speech
    private lateinit var sensors: SensorManager
    private lateinit var models: Models
    private val camExec = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pageReady = false
    private var cameraBound = false
    private var cvOk = false
    private val queue = ArrayList<String>()
    private var utt = 0
    @Volatile private var lastState = ""
    @Volatile private var lastQuality = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        cvOk = try { OpenCVLoader.initLocal() } catch (e: Throwable) { false }

        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        tracker = Tracker(this)
        renderer = BoardRenderer(this, tracker)
        speech = Speech(this)
        models = Models(this, renderer)

        val root = FrameLayout(this)
        gl = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        web = WebView(this)
        web.setBackgroundColor(Color.TRANSPARENT)
        loading = TextView(this).apply {
            text = "Procurando atualização do jogo…"
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(27, 19, 13))
        }
        val mp = FrameLayout.LayoutParams.MATCH_PARENT
        root.addView(gl, FrameLayout.LayoutParams(mp, mp))
        root.addView(web, FrameLayout.LayoutParams(mp, mp))
        root.addView(loading, FrameLayout.LayoutParams(mp, mp))
        setContentView(root)
        hideBars()

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        WebView.setWebContentsDebuggingEnabled(true)
        web.addJavascriptInterface(Bridge(), "Nativo")

        Content.localDir(this).mkdirs()
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/web/", WebViewAssetLoader.InternalStoragePathHandler(this, Content.localDir(this)))
            .build()
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.host != "appassets.androidplatform.net"
        }

        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.language = Locale("pt", "BR")
                ttsReady = true
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { runOnUiThread { if (speech.wanted) speech.pause() } }
                    override fun onDone(id: String?) { runOnUiThread { if (speech.wanted) speech.resume() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { runOnUiThread { if (speech.wanted) speech.resume() } }
                })
            }
        }

        Thread {
            Content.update(this)
            runOnUiThread { loadGame() }
        }.start()

        if (hasCamera()) startCamera()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
    }

    private fun loadGame() {
        val path = if (Content.useLocal(this)) "/web/index.html" else "/assets/web/index.html"
        web.loadUrl("https://appassets.androidplatform.net$path")
        loading.visibility = View.GONE
    }

    private fun hideBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun readLens(cam: Camera) {
        try {
            val info = Camera2CameraInfo.from(cam.cameraInfo)
            val f = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val sz = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (f != null && sz != null && sz.width > 0f) {
                val r = (f / sz.width).toDouble()
                if (r in 0.4..1.6) tracker.focalRatio = r
            }
        } catch (e: Exception) { }
    }

    private fun startCamera() {
        if (cameraBound) return
        if (!cvOk) {
            sendMessage("Não consegui carregar a parte de visão do app neste celular.")
            return
        }
        val fut = ProcessCameraProvider.getInstance(this)
        fut.addListener({
            try {
                val provider = fut.get()
                val sel = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(sel)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(camExec, tracker)
                provider.unbindAll()
                val cam = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                readLens(cam)
                cameraBound = true
            } catch (e: Exception) {
                sendMessage("Não consegui abrir a câmera: " + (e.message ?: e.javaClass.simpleName))
            }
        }, mainExecutor)
    }

    override fun onResume() {
        super.onResume()
        val s = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (s != null) sensors.registerListener(tracker, s, SensorManager.SENSOR_DELAY_GAME)
        else sendMessage("Este celular não tem giroscópio, então o tabuleiro não consegue ficar no chão.")
        gl.onResume()
    }

    override fun onPause() {
        super.onPause()
        sensors.unregisterListener(tracker)
        gl.onPause()
        speech.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        speech.destroy()
        tts?.shutdown()
        camExec.shutdown()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasCamera()) startCamera()
        else if (requestCode == 1) sendMessage("Sem a câmera não dá para ver o tabuleiro no chão. Libere em Configurações > Apps > Xadrez no chão > Permissões.")
    }

    /* ---------- mensagens para a página ---------- */
    fun sendJs(o: JSONObject) {
        val js = "window.onNative&&window.onNative(" + o.toString() + ")"
        runOnUiThread { if (pageReady) web.evaluateJavascript(js, null) else queue.add(js) }
    }

    fun sendState(state: String, quality: String) {
        if (state != lastState) {
            lastState = state
            sendJs(JSONObject().put("type", "tracking").put("state", state))
        }
        if (quality != lastQuality) {
            lastQuality = quality
            sendJs(JSONObject().put("type", "quality").put("q", quality))
        }
    }

    fun sendSize(m: Float) = sendJs(JSONObject().put("type", "size").put("m", m.toDouble()))
    fun sendMessage(t: String) = sendJs(JSONObject().put("type", "message").put("text", t))
    fun sendTap(sq: String?) = sendJs(JSONObject().put("type", "tap").put("sq", sq ?: JSONObject.NULL))
    fun sendSpeechState(on: Boolean) = sendJs(JSONObject().put("type", "speechState").put("on", on))
    fun sendSpeech(text: String, alts: List<String>, final: Boolean) =
        sendJs(JSONObject().put("type", "speech").put("text", text).put("alts", JSONArray(alts)).put("final", final))

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            sendMessage("Libere o microfone e toque de novo em Falar jogada.")
            sendSpeechState(false)
            return
        }
        speech.start()
    }

    private fun speakText(t: String) {
        if (!ttsReady) return
        utt++
        tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u$utt")
    }

    inner class Bridge {
        @JavascriptInterface fun setScene(json: String) = renderer.postScene(json)
        @JavascriptInterface fun setModels(json: String) = renderer.postModels(json)
        @JavascriptInterface fun setSize(m: Double) { renderer.sizeM = m.toFloat().coerceIn(0.3f, 3.5f) }
        @JavascriptInterface fun place(): Boolean = tracker.requestPlace()
        @JavascriptInterface fun unplace() = tracker.requestUnplace()
        @JavascriptInterface fun tap(x: Double, y: Double) = renderer.queueTap(x.toFloat(), y.toFloat())
        @JavascriptInterface fun setMode(m: String) { renderer.mode = if (m == "model") "model" else "chess" }
        @JavascriptInterface fun setModelSize(m: Double) { renderer.modelSize = m.toFloat().coerceIn(0.03f, 5f) }
        @JavascriptInterface fun loadModel(name: String) = models.loadRemote(name)
        @JavascriptInterface fun pickModel() { runOnUiThread { models.pick() } }
        @JavascriptInterface fun setAnim(i: Int) = renderer.setAnim(i)
        @JavascriptInterface fun drag(start: Boolean, x: Double, y: Double) = renderer.queueGesture(if (start) 0 else 1, x.toFloat(), y.toFloat())
        @JavascriptInterface fun pinch(scale: Double, turn: Double) = renderer.queueGesture(2, scale.toFloat(), turn.toFloat())
        @JavascriptInterface fun adjust(on: Boolean) { renderer.adjusting = on }
        @JavascriptInterface fun corner(i: Int, x: Double, y: Double) = renderer.queueCorner(i, x.toFloat(), y.toFloat())
        @JavascriptInterface fun listen(on: Boolean) { runOnUiThread { if (on) startListening() else speech.stop() } }
        @JavascriptInterface fun speak(t: String) { runOnUiThread { speakText(t) } }
        @JavascriptInterface fun ready() {
            runOnUiThread {
                pageReady = true
                val v = Content.currentVersion(this@MainActivity)
                val app = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
                for (js in queue) web.evaluateJavascript(js, null)
                queue.clear()
                val st = lastState; val q = lastQuality
                lastState = ""; lastQuality = ""
                sendState(st, q)
                sendJs(JSONObject().put("type", "version").put("content", v).put("app", app).put("mode", "floor"))
            }
        }
    }
}
