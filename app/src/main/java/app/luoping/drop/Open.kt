package app.luoping.drop

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

object Open {
    fun file(context: Context, item: InboxFile) {
        if (item.kind == InboxFile.Kind.APK) {
            installApk(context, item)
            return
        }
        val cls = when (item.kind) {
            InboxFile.Kind.IMAGE -> ImageViewerActivity::class.java
            InboxFile.Kind.PDF -> PdfViewerActivity::class.java
            InboxFile.Kind.HTML, InboxFile.Kind.LINK -> HtmlViewerActivity::class.java
            InboxFile.Kind.APK, InboxFile.Kind.OTHER -> {
                Toast.makeText(context, R.string.unsupported, Toast.LENGTH_SHORT).show()
                return
            }
        }
        val intent = Intent(context, cls)
            .putExtra("path", item.path)
            .putExtra("name", item.name)
        if (context !is android.app.Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun installApk(context: Context, item: InboxFile) {
        val apk = File(item.path)
        if (!apk.exists()) {
            Toast.makeText(context, "安装包不在了", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, "先给落屏开「安装未知应用」", Toast.LENGTH_LONG).show()
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData(Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (_: Exception) {
                Toast.makeText(context, "到系统设置里给落屏开未知来源", Toast.LENGTH_LONG).show()
            }
            return
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk,
        )
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "系统不让装这个包", Toast.LENGTH_SHORT).show()
        }
    }
}
