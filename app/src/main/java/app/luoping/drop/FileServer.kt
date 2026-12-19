package app.luoping.drop

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.net.URI
import java.net.URLDecoder

class FileServer(
    private val appContext: Context,
    port: Int,
) : NanoHTTPD(port) {
    private val store = FileStore(appContext)
    private val page: String by lazy {
        appContext.assets.open("upload.html").bufferedReader().use { it.readText() }
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return cors(newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, ""))
        }
        val uri = session.uri
        return try {
            when {
                session.method == Method.GET && (uri == "/" || uri == "/index.html") ->
                    cors(newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page))
                session.method == Method.GET && uri == "/health" ->
                    json("""{"ok":true}""")
                session.method == Method.POST && uri == "/upload" -> upload(session)
                session.method == Method.POST && uri == "/open-url" -> openUrl(session)
                else -> cors(newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found"))
            }
        } catch (e: Exception) {
            json("""{"ok":false,"error":${quote(e.message ?: "error")}}""", Response.Status.INTERNAL_ERROR)
        }
    }

    private fun upload(session: IHTTPSession): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val tmpPath = files["file"] ?: return json("""{"ok":false,"error":"没有文件"}""", Response.Status.BAD_REQUEST)
        val original = decodeName(session.parms["filename"]) ?: session.parms["file"] ?: "file"
        val tmp = File(tmpPath)
        if (!tmp.exists()) {
            return json("""{"ok":false,"error":"上传失败"}""", Response.Status.BAD_REQUEST)
        }
        val saved = store.save(original, tmp)
        val open = session.parms["open"] == "1"
        Hub.emit(Hub.Event.Received(saved, open))
        return json(
            """{"ok":true,"id":${quote(saved.id)},"name":${quote(saved.name)},"kind":${quote(saved.kind.name)}}""",
        )
    }

    private fun openUrl(session: IHTTPSession): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val raw = decodeName(session.parms["url"]) ?: session.parms["url"].orEmpty()
        val url = httpUrl(raw) ?: return json("""{"ok":false,"error":"不是网址"}""", Response.Status.BAD_REQUEST)
        val saved = store.saveLink(url)
        val open = session.parms["open"] != "0"
        Hub.emit(Hub.Event.Received(saved, open))
        return json(
            """{"ok":true,"id":${quote(saved.id)},"name":${quote(saved.name)},"kind":${quote(saved.kind.name)}}""",
        )
    }

    private fun httpUrl(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        val withScheme = if (s.startsWith("http://", true) || s.startsWith("https://", true)) s else "https://$s"
        return try {
            val u = URI(withScheme)
            val scheme = u.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") null
            else if (u.host.isNullOrBlank()) null
            else withScheme
        } catch (_: Exception) {
            null
        }
    }

    private fun json(body: String, status: Response.Status = Response.Status.OK): Response {
        return cors(newFixedLengthResponse(status, "application/json; charset=utf-8", body))
    }

    private fun cors(res: Response): Response {
        res.addHeader("Access-Control-Allow-Origin", "*")
        res.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        res.addHeader("Access-Control-Allow-Headers", "Content-Type")
        return res
    }

    private fun decodeName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return try {
            URLDecoder.decode(raw, "UTF-8").trim().ifBlank { null }
        } catch (_: Exception) {
            raw
        }
    }

    private fun quote(s: String): String {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    }
}
