package app.luoping.drop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.UUID

class ReceiverService : Service() {
    private var server: FileServer? = null
    private var dlnaHttp: DlnaHttpServer? = null
    private var ssdp: SsdpServer? = null

    private val hubListener: (Hub.Event) -> Unit = { event ->
        if (event is Hub.Event.CastOpen && !Hub.mainForeground) {
            val intent = Intent(this, VideoPlayerActivity::class.java)
                .putExtra(VideoPlayerActivity.EXTRA_URI, event.uri)
                .putExtra(VideoPlayerActivity.EXTRA_TITLE, event.title)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            try {
                startActivity(intent)
            } catch (_: Exception) {
                notifyCastPending(intent, event.title)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1, notification)
        }
        Hub.listen(hubListener)
        startServers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (server == null || dlnaHttp == null) startServers()
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        Hub.unlisten(hubListener)
        stopDlna()
        try {
            server?.stop()
        } catch (_: Exception) {
        }
        server = null
    }

    private fun startServers() {
        val ip = Lan.ipv4()
        if (ip == null) {
            Hub.emit(Hub.Event.Failed(getString(R.string.no_wifi)))
            return
        }
        if (server == null) {
            startHttp(ip)
        }
        if (dlnaHttp == null) {
            startDlna(ip)
        }
    }

    private fun startHttp(ip: String) {
        var last: Exception? = null
        for (port in PORTS) {
            try {
                val s = FileServer(applicationContext, port)
                s.start(NanoTimeout, false)
                server = s
                Hub.emit(Hub.Event.Ready("http://$ip:$port"))
                return
            } catch (e: Exception) {
                last = e
            }
        }
        Hub.emit(Hub.Event.Failed(last?.message ?: getString(R.string.no_wifi)))
    }

    private fun startDlna(ip: String) {
        val friendlyName = getString(R.string.app_name)
        val udn = persistentUdn()
        for (port in DLNA_PORTS) {
            try {
                val http = DlnaHttpServer(applicationContext, port, udn, friendlyName)
                http.start()
                dlnaHttp = http
                val location = "http://$ip:$port/dlna/device.xml"
                val discover = SsdpServer(applicationContext, udn, location)
                discover.start()
                ssdp = discover
                Hub.emit(Hub.Event.DlnaReady(friendlyName))
                return
            } catch (_: Exception) {
                stopDlna()
            }
        }
    }

    private fun stopDlna() {
        try {
            ssdp?.stop()
        } catch (_: Exception) {
        }
        ssdp = null
        try {
            dlnaHttp?.stop()
        } catch (_: Exception) {
        }
        dlnaHttp = null
    }

    private fun persistentUdn(): String {
        val prefs = getSharedPreferences("luoping_dlna", MODE_PRIVATE)
        val existing = prefs.getString("udn", null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("udn", created).apply()
        return created
    }

    private fun createChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .build()
    }

    private fun notifyCastPending(playerIntent: Intent, title: String) {
        val pending = PendingIntent.getActivity(
            this,
            2,
            playerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.dlna_playing))
            .setContentText(title.ifBlank { getString(R.string.dlna_tap_to_watch) })
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .build()
        getSystemService(NotificationManager::class.java).notify(2, notif)
    }

    companion object {
        private const val CHANNEL = "receiver"
        private val PORTS = 18765..18769
        private val DLNA_PORTS = 18770..18779
        private const val NanoTimeout = 10_000
    }
}
