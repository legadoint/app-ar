package com.legadoint.xadrezar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableException
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var gl: GLSurfaceView
    private lateinit var web: WebView
    private lateinit var loading: TextView
    private lateinit var renderer: ArRenderer
    private lateinit var speech: Speech
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var session: Session? = null
    private var installRequested = false
    private var pageReady = false
    private val queue = ArrayList<String>()
    private var utt = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        renderer = ArRenderer(this)
        speech = Speech(this)

        val root = FrameLayout(this)
        gl = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setWillNotDraw(false)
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
        web.settings.mediaPlaybackRequiresUserGesture = false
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

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // a página do jogo não abre outros sites
                return request.url.host != "appassets.androidplatform.net"
            }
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

    @Suppress("DEPRECATION")
    fun displayRotation(): Int = (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation

    private fun hasPerms() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        if (!hasPerms()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        if (session == null) {
            try {
                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; return }
                    else -> {}
                }
                val s = Session(this)
                val cfg = Config(s)
                cfg.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                cfg.lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
                cfg.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                cfg.focusMode = Config.FocusMode.AUTO
                s.configure(cfg)
                session = s
                renderer.session = s
            } catch (e: UnavailableException) {
                sendJs(JSONObject().put("type", "tracking").put("state", "nocamera"))
                sendMessage("O AR do Google não está disponível neste celular (" + e.javaClass.simpleName + "). Dá para jogar pelo tabuleiro 2D nos Ajustes.")
                return
            } catch (e: Exception) {
                sendMessage("Não consegui abrir o AR: " + (e.message ?: e.javaClass.simpleName))
                return
            }
        }
        try {
            session?.resume()
        } catch (e: CameraNotAvailableException) {
            sendMessage("A câmera está em uso por outro app. Feche o outro app e volte aqui.")
            session = null
            renderer.session = null
            return
        }
        gl.onResume()
    }

    override fun onPause() {
        super.onPause()
        gl.onPause()
        session?.pause()
        speech.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        speech.destroy()
        tts?.shutdown()
        session?.close()
        session = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!hasPerms()) {
            sendMessage("Sem a câmera não dá para ver o tabuleiro no chão. Libere em Configurações > Apps > Xadrez no chão > Permissões.")
        }
    }

    /* ---------- mensagens para a página ---------- */
    fun sendJs(o: JSONObject) {
        val js = "window.onNative&&window.onNative(" + o.toString() + ")"
        runOnUiThread {
            if (pageReady) web.evaluateJavascript(js, null) else queue.add(js)
        }
    }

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
        @JavascriptInterface fun place(): Boolean = renderer.requestPlace()
        @JavascriptInterface fun unplace() = renderer.requestUnplace()
        @JavascriptInterface fun tap(x: Double, y: Double) = renderer.queueTap(x.toFloat(), y.toFloat())
        @JavascriptInterface fun listen(on: Boolean) { runOnUiThread { if (on) startListening() else speech.stop() } }
        @JavascriptInterface fun speak(t: String) { runOnUiThread { speakText(t) } }
        @JavascriptInterface fun ready() {
            runOnUiThread {
                pageReady = true
                val v = Content.currentVersion(this@MainActivity)
                val app = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
                for (js in queue) web.evaluateJavascript(js, null)
                queue.clear()
                renderer.resendState()
                sendJs(JSONObject().put("type", "version").put("content", v).put("app", app))
            }
        }
    }
}
