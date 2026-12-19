package app.luoping.drop

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var store: FileStore
    private lateinit var adapter: FileAdapter
    private lateinit var qrView: ImageView
    private lateinit var urlView: TextView
    private lateinit var hintView: TextView
    private lateinit var listView: RecyclerView
    private lateinit var emptyView: TextView

    private val listener: (Hub.Event) -> Unit = { event ->
        runOnUiThread {
            when (event) {
                is Hub.Event.Ready -> showUrl(event.url)
                is Hub.Event.Failed -> showError(event.message)
                is Hub.Event.Received -> {
                    reload()
                    if (event.open) Open.file(this, event.file)
                }
                is Hub.Event.DlnaReady -> {
                    Hub.baseUrl?.let { showUrl(it) }
                }
                is Hub.Event.CastOpen -> {
                    openCast(event.uri, event.title)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        store = FileStore(this)
        qrView = findViewById(R.id.qr)
        urlView = findViewById(R.id.url)
        hintView = findViewById(R.id.hint)
        listView = findViewById(R.id.list)
        emptyView = findViewById(R.id.empty)
        findViewById<Button>(R.id.refresh).setOnClickListener { restartService() }
        findViewById<Button>(R.id.clear).setOnClickListener { confirmClear() }

        adapter = FileAdapter(
            onOpen = { Open.file(this, it) },
            onDelete = { confirmDelete(it) },
        )
        listView.layoutManager = LinearLayoutManager(this)
        listView.adapter = adapter

        askNotify()
        startService()
        Hub.baseUrl?.let { showUrl(it) }
        Hub.error?.let { showError(it) }
        reload()
    }

    override fun onStart() {
        super.onStart()
        Hub.listen(listener)
    }

    override fun onResume() {
        super.onResume()
        Hub.mainForeground = true
    }

    override fun onPause() {
        Hub.mainForeground = false
        super.onPause()
    }

    override fun onStop() {
        Hub.unlisten(listener)
        super.onStop()
    }

    private fun openCast(uri: String, title: String) {
        val intent = Intent(this, VideoPlayerActivity::class.java)
            .putExtra(VideoPlayerActivity.EXTRA_URI, uri)
            .putExtra(VideoPlayerActivity.EXTRA_TITLE, title)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
    }

    private fun startService() {
        ContextCompat.startForegroundService(this, Intent(this, ReceiverService::class.java))
    }

    private fun restartService() {
        stopService(Intent(this, ReceiverService::class.java))
        startService()
    }

    private fun showUrl(url: String) {
        urlView.text = url
        val dlna = Hub.dlnaName
        hintView.text = if (dlna != null) {
            getString(R.string.waiting_hint_dlna, dlna)
        } else {
            getString(R.string.waiting_hint)
        }
        qrView.setImageBitmap(Qr.bitmap(url))
    }

    private fun showError(message: String) {
        urlView.text = ""
        hintView.text = message
        qrView.setImageDrawable(null)
    }

    private fun reload() {
        val items = store.list()
        adapter.submit(items)
        val empty = items.isEmpty()
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        listView.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage(R.string.confirm_clear)
            .setPositiveButton(R.string.clear_all) { _, _ ->
                store.clear()
                reload()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(item: InboxFile) {
        AlertDialog.Builder(this)
            .setMessage(R.string.confirm_delete)
            .setPositiveButton(R.string.delete) { _, _ ->
                store.delete(item.id)
                reload()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askNotify() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private class FileAdapter(
        val onOpen: (InboxFile) -> Unit,
        val onDelete: (InboxFile) -> Unit,
    ) : RecyclerView.Adapter<FileAdapter.VH>() {
        private val items = mutableListOf<InboxFile>()
        private val fmt = SimpleDateFormat("HH:mm", Locale.CHINA)

        fun submit(next: List<InboxFile>) {
            items.clear()
            items.addAll(next)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.name.text = item.name
            holder.meta.text = if (item.kind == InboxFile.Kind.LINK) {
                "${label(item.kind)}  ·  ${fmt.format(Date(item.addedAt))}"
            } else {
                "${label(item.kind)}  ·  ${size(item.size)}  ·  ${fmt.format(Date(item.addedAt))}"
            }
            holder.open.setOnClickListener { onOpen(item) }
            holder.delete.setOnClickListener { onDelete(item) }
            holder.itemView.setOnClickListener { onOpen(item) }
        }

        override fun getItemCount() = items.size

        private fun label(kind: InboxFile.Kind) = when (kind) {
            InboxFile.Kind.IMAGE -> "图片"
            InboxFile.Kind.PDF -> "PDF"
            InboxFile.Kind.HTML -> "HTML"
            InboxFile.Kind.APK -> "安装包"
            InboxFile.Kind.LINK -> "网页"
            InboxFile.Kind.OTHER -> "文件"
        }

        private fun size(n: Long): String {
            if (n < 1024) return "${n} B"
            if (n < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", n / 1024.0)
            return String.format(Locale.CHINA, "%.1f MB", n / (1024.0 * 1024))
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.name)
            val meta: TextView = v.findViewById(R.id.meta)
            val open: Button = v.findViewById(R.id.open)
            val delete: Button = v.findViewById(R.id.delete)
        }
    }
}
