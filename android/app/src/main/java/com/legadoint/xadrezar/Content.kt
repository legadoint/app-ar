package com.legadoint.xadrezar

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Baixa a parte do jogo (pasta web/ do repositório) quando há versão nova.
 * O app instalado fica igual; só estes arquivos mudam.
 */
object Content {
    const val BASE = "https://raw.githubusercontent.com/legadoint/app-ar/main/web/"
    private val SAFE = Regex("^[A-Za-z0-9_\\-]+(/[A-Za-z0-9_\\-]+)*\\.[A-Za-z0-9]+$")

    fun localDir(ctx: Context) = File(ctx.filesDir, "web")

    private fun versionOf(text: String?): Int =
        try { if (text == null) 0 else JSONObject(text).optInt("version", 0) } catch (e: Exception) { 0 }

    fun bundledVersion(ctx: Context): Int =
        try { versionOf(ctx.assets.open("web/version.json").bufferedReader().use { it.readText() }) } catch (e: Exception) { 0 }

    fun localVersion(ctx: Context): Int {
        val d = localDir(ctx)
        val v = File(d, "version.json")
        if (!v.exists() || !File(d, "index.html").exists()) return 0
        return versionOf(v.readText())
    }

    /** Usa a cópia baixada só se ela for mais nova que a que veio no APK. */
    fun useLocal(ctx: Context) = localVersion(ctx) > bundledVersion(ctx)

    fun currentVersion(ctx: Context) = maxOf(localVersion(ctx), bundledVersion(ctx))

    /** Retorna a versão nova baixada, ou 0 se nada mudou ou não deu para baixar. */
    fun update(ctx: Context): Int {
        return try {
            val text = String(get(BASE + "version.json?t=" + System.currentTimeMillis()), Charsets.UTF_8)
            val o = JSONObject(text)
            val v = o.getInt("version")
            if (v <= currentVersion(ctx)) return 0
            val files = o.getJSONArray("files")
            val tmp = File(ctx.filesDir, "web-tmp")
            tmp.deleteRecursively(); tmp.mkdirs()
            for (i in 0 until files.length()) {
                val name = files.getString(i)
                if (!SAFE.matches(name)) throw IllegalArgumentException("nome de arquivo inválido")
                val dest = File(tmp, name)
                dest.parentFile?.mkdirs()
                dest.writeBytes(get(BASE + name + "?v=" + v))
            }
            if (!File(tmp, "index.html").exists()) throw IllegalStateException("sem index.html")
            File(tmp, "version.json").writeText(text)
            val dir = localDir(ctx)
            dir.deleteRecursively()
            if (!tmp.renameTo(dir)) throw IllegalStateException("não consegui trocar os arquivos")
            v
        } catch (e: Exception) {
            0
        }
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 8000
        c.useCaches = false
        c.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP " + c.responseCode)
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}
