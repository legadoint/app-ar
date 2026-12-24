package com.legadoint.xadrezar

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Reconhecimento de voz do Android em português, ouvindo sem parar até desligar. */
class Speech(private val act: MainActivity) : RecognitionListener {
    private val handler = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    var wanted = false
        private set
    private var paused = false
    private var running = false

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(act)) {
            act.sendMessage("Este celular não tem reconhecimento de voz disponível. Instale ou ative o app Google e tente de novo, ou digite a jogada.")
            act.sendSpeechState(false)
            return
        }
        wanted = true
        act.sendSpeechState(true)
        begin()
    }

    fun stop() {
        wanted = false
        handler.removeCallbacksAndMessages(null)
        try { sr?.cancel() } catch (e: Exception) {}
        running = false
        act.sendSpeechState(false)
    }

    /** Para enquanto o app fala, para não ouvir a própria voz. */
    fun pause() {
        paused = true
        handler.removeCallbacksAndMessages(null)
        try { sr?.cancel() } catch (e: Exception) {}
        running = false
    }

    fun resume() {
        paused = false
        restart(250)
    }

    fun destroy() {
        stop()
        try { sr?.destroy() } catch (e: Exception) {}
        sr = null
    }

    private fun begin() {
        if (!wanted || paused || running) return
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(act).also { it.setRecognitionListener(this) }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, act.packageName)
        }
        try {
            sr?.startListening(i)
            running = true
        } catch (e: Exception) {
            running = false
            restart(800)
        }
    }

    private fun restart(delay: Long) {
        if (!wanted || paused) return
        handler.postDelayed({ begin() }, delay)
    }

    override fun onResults(results: Bundle?) {
        running = false
        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        if (!list.isNullOrEmpty()) act.sendSpeech(list[0], list.drop(1), true)
        restart(200)
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val t = list?.firstOrNull()
        if (!t.isNullOrBlank()) act.sendSpeech(t, emptyList(), false)
    }

    override fun onError(error: Int) {
        running = false
        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                wanted = false
                act.sendSpeechState(false)
                act.sendMessage("O microfone não foi liberado. Libere em Configurações > Apps > Xadrez no chão > Permissões.")
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                try { sr?.cancel() } catch (e: Exception) {}
                restart(900)
            }
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> restart(1500)
            else -> restart(300)
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
