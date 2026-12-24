package com.legadoint.xadrezar

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Busca os modelos 3D: da pasta modelos/ do GitHub ou de um arquivo do celular. */
class Models(private val act: MainActivity, private val renderer: BoardRenderer) {
    companion object {
        const val BASE = "https://raw.githubusercontent.com/legadoint/app-ar/main/modelos/"
        const val MAX_BYTES = 80L * 1024 * 1024
        private val SAFE = Regex("^[A-Za-z0-9_\\-]+(\\.[A-Za-z0-9_\\-]+)*\\.(glb|gltf)$")
    }

    private val picker = act.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) loadUri(uri) }

    private fun status(state: String, text: String, name: String = "") =
        act.sendJs(JSONObject().put("type", "model").put("state", state).put("text", text).put("name", name))

    fun pick() {
        try { picker.launch(arrayOf("model/gltf-binary", "model/gltf+json", "application/octet-stream", "*/*")) }
        catch (e: Exception) { status("error", "Não consegui abrir os arquivos do celular.") }
    }

    fun loadRemote(name: String) {
        if (!SAFE.matches(name)) { status("error", "Nome de modelo inválido."); return }
        status("loading", "Baixando $name…", name)
        Thread {
            try {
                val dir = File(act.filesDir, "modelos").also { it.mkdirs() }
                val f = File(dir, name)
                val bytes = try { download(BASE + name) } catch (e: Exception) {
                    if (f.exists()) f.readBytes() else throw e
                }
                if (!f.exists() || f.length() != bytes.size.toLong()) f.writeBytes(bytes)
                open(bytes, name)
            } catch (e: Exception) {
                status("error", "Não consegui baixar $name: " + (e.message ?: e.javaClass.simpleName), name)
            }
        }.start()
    }

    private fun loadUri(uri: Uri) {
        var name = "modelo.glb"
        try {
            act.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) name = c.getString(i) ?: name
            }
        } catch (e: Exception) { }
        status("loading", "Abrindo $name…", name)
        Thread {
            try {
                val bytes = act.contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(1 shl 16)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw IllegalStateException("o arquivo passa de 80 MB")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IllegalStateException("não consegui ler o arquivo")
                open(bytes, name)
            } catch (e: Exception) {
                status("error", "Não consegui abrir $name: " + (e.message ?: e.javaClass.simpleName), name)
            }
        }.start()
    }

    private fun open(bytes: ByteArray, name: String) {
        try {
            val g = Gltf.parse(bytes)
            status("loading", "Preparando $name…", name)
            renderer.postModel(g, name)
        } catch (e: Gltf.Unsupported) {
            status("error", "Este arquivo não abriu: " + e.message + ". Me mande o modelo que eu converto.", name)
        } catch (e: OutOfMemoryError) {
            status("error", "O modelo $name é grande demais para este celular.", name)
        } catch (e: Exception) {
            status("error", "Este arquivo não abriu: " + (e.message ?: e.javaClass.simpleName) + ". Ele precisa ser .glb (glTF).", name)
        }
    }

    private fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 30000; c.useCaches = false
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP " + c.responseCode)
            val len = c.contentLengthLong
            if (len > MAX_BYTES) throw IllegalStateException("o arquivo passa de 80 MB")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }
}
