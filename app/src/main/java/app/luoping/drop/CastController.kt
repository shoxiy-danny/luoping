package app.luoping.drop

import android.content.Context
import android.media.AudioManager
import kotlin.math.roundToInt

object CastController {
    interface PlayerBridge {
        fun onCastLoad(uri: String, title: String, autoPlay: Boolean)
        fun onCastPlay()
        fun onCastPause()
        fun onCastStop()
        fun onCastSeek(positionMs: Long)
    }

    data class Snapshot(
        val transportState: String,
        val uri: String,
        val meta: String,
        val title: String,
        val nextUri: String,
        val nextMeta: String,
        val durationMs: Long,
        val positionMs: Long,
        val wantPlaying: Boolean,
        val pendingSeekMs: Long?,
    )

    private val lock = Any()
    private var bridge: PlayerBridge? = null
    private var transportState: String = "NO_MEDIA_PRESENT"
    private var currentUri: String = ""
    private var currentMeta: String = ""
    private var currentTitle: String = ""
    private var nextUri: String = ""
    private var nextMeta: String = ""
    private var durationMs: Long = 0L
    private var positionMs: Long = 0L
    private var wantPlaying: Boolean = false
    private var pendingSeekMs: Long? = null

    fun attach(player: PlayerBridge): Snapshot = synchronized(lock) {
        bridge = player
        val snap = snapshotLocked()
        pendingSeekMs = null
        snap
    }

    fun detach(player: PlayerBridge) = synchronized(lock) {
        if (bridge === player) {
            bridge = null
            if (transportState == "PLAYING" || transportState == "PAUSED_PLAYBACK" || transportState == "TRANSITIONING") {
                transportState = "STOPPED"
            }
            wantPlaying = false
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) { snapshotLocked() }

    private fun snapshotLocked() = Snapshot(
        transportState = transportState,
        uri = currentUri,
        meta = currentMeta,
        title = currentTitle,
        nextUri = nextUri,
        nextMeta = nextMeta,
        durationMs = durationMs,
        positionMs = positionMs,
        wantPlaying = wantPlaying,
        pendingSeekMs = pendingSeekMs,
    )

    fun setAvTransportUri(uri: String, meta: String) {
        val title = DlnaXml.extractTitleFromDidl(meta) ?: ""
        val active: PlayerBridge?
        synchronized(lock) {
            currentUri = uri
            currentMeta = meta
            currentTitle = title
            durationMs = 0L
            positionMs = 0L
            pendingSeekMs = null
            wantPlaying = false
            transportState = if (uri.isBlank()) "NO_MEDIA_PRESENT" else "TRANSITIONING"
            active = bridge
        }
        if (uri.isNotBlank() && active != null) {
            active.onCastLoad(uri, title, autoPlay = false)
        }
    }

    fun setNextAvTransportUri(uri: String, meta: String) = synchronized(lock) {
        nextUri = uri
        nextMeta = meta
    }

    fun play() {
        val active: PlayerBridge?
        val uri: String
        val title: String
        synchronized(lock) {
            uri = currentUri
            title = currentTitle
            if (uri.isBlank()) return
            wantPlaying = true
            if (transportState != "PLAYING") {
                transportState = "TRANSITIONING"
            }
            active = bridge
        }
        if (active != null) {
            active.onCastPlay()
        } else {
            Hub.emit(Hub.Event.CastOpen(uri, title))
        }
    }

    fun pause() {
        val active: PlayerBridge?
        synchronized(lock) {
            wantPlaying = false
            if (currentUri.isNotBlank()) {
                transportState = "PAUSED_PLAYBACK"
            }
            active = bridge
        }
        active?.onCastPause()
    }

    fun stop() {
        val active: PlayerBridge?
        synchronized(lock) {
            wantPlaying = false
            pendingSeekMs = null
            positionMs = 0L
            transportState = if (currentUri.isBlank()) "NO_MEDIA_PRESENT" else "STOPPED"
            active = bridge
        }
        active?.onCastStop()
    }

    fun seek(targetMs: Long) {
        val safe = targetMs.coerceAtLeast(0L)
        val active: PlayerBridge?
        synchronized(lock) {
            positionMs = safe
            active = bridge
            if (active == null) {
                pendingSeekMs = safe
            }
        }
        active?.onCastSeek(safe)
    }

    fun updatePlayback(state: String, position: Long, duration: Long) = synchronized(lock) {
        transportState = state
        if (position >= 0L) positionMs = position
        if (duration > 0L) durationMs = duration
    }

    fun getVolume(context: Context): Int {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((cur * 100.0) / max).roundToInt().coerceIn(0, 100)
    }

    fun setVolume(context: Context, volume0To100: Int) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = ((volume0To100.coerceIn(0, 100) / 100.0) * max).roundToInt().coerceIn(0, max)
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (_: SecurityException) {
        }
    }

    fun getMute(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            audio.isStreamMute(AudioManager.STREAM_MUSIC) || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        } catch (_: Exception) {
            false
        }
    }

    fun setMute(context: Context, mute: Boolean) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                0,
            )
        } catch (_: SecurityException) {
        }
    }
}
