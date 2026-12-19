package app.luoping.drop

data class InboxFile(
    val id: String,
    val name: String,
    val path: String,
    val kind: Kind,
    val size: Long,
    val addedAt: Long,
) {
    enum class Kind { IMAGE, PDF, HTML, APK, LINK, OTHER }

    companion object {
        fun kindOf(name: String): Kind {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif" -> Kind.IMAGE
                "pdf" -> Kind.PDF
                "html", "htm" -> Kind.HTML
                "apk" -> Kind.APK
                else -> Kind.OTHER
            }
        }
    }
}
