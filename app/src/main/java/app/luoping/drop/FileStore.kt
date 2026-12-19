package app.luoping.drop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class FileStore(context: Context) {
    private val root = File(context.filesDir, "inbox").apply { mkdirs() }
    private val dataDir = File(root, "data").apply { mkdirs() }
    private val indexFile = File(root, "index.json")
    private val lock = Any()

    fun list(): List<InboxFile> = synchronized(lock) { readIndex() }

    fun save(originalName: String, src: File): InboxFile = synchronized(lock) {
        val id = UUID.randomUUID().toString().take(8)
        val safe = sanitize(originalName)
        val dest = File(dataDir, "${id}_$safe")
        src.copyTo(dest, overwrite = true)
        val item = InboxFile(
            id = id,
            name = originalName.ifBlank { safe },
            path = dest.absolutePath,
            kind = InboxFile.kindOf(originalName),
            size = dest.length(),
            addedAt = System.currentTimeMillis(),
        )
        val next = listOf(item) + readIndex()
        writeIndex(next)
        item
    }

    fun saveLink(url: String): InboxFile = synchronized(lock) {
        val id = UUID.randomUUID().toString().take(8)
        val item = InboxFile(
            id = id,
            name = url,
            path = url,
            kind = InboxFile.Kind.LINK,
            size = 0,
            addedAt = System.currentTimeMillis(),
        )
        writeIndex(listOf(item) + readIndex())
        item
    }

    fun delete(id: String) = synchronized(lock) {
        val items = readIndex()
        items.find { it.id == id }?.let { dropFile(it) }
        writeIndex(items.filterNot { it.id == id })
    }

    fun clear() = synchronized(lock) {
        dataDir.listFiles()?.forEach { it.delete() }
        writeIndex(emptyList())
    }

    private fun dropFile(item: InboxFile) {
        if (item.kind == InboxFile.Kind.LINK) return
        val f = File(item.path)
        if (f.exists()) f.delete()
    }

    private fun readIndex(): List<InboxFile> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                InboxFile(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    path = o.getString("path"),
                    kind = InboxFile.Kind.valueOf(o.optString("kind", "OTHER")),
                    size = o.optLong("size"),
                    addedAt = o.optLong("addedAt"),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeIndex(items: List<InboxFile>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("path", item.path)
                    .put("kind", item.kind.name)
                    .put("size", item.size)
                    .put("addedAt", item.addedAt),
            )
        }
        indexFile.writeText(arr.toString())
    }

    private fun sanitize(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.replace(Regex("[^A-Za-z0-9._\\u4e00-\\u9fff-]"), "_")
        return cleaned.take(80).ifBlank { "file" }
    }
}
