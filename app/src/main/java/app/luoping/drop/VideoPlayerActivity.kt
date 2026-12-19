package app.luoping.drop

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

class VideoPlayerActivity : AppCompatActivity(), CastController.PlayerBridge {
    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var titleView: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView

    private var player: ExoPlayer? = null
    private var currentUri: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())

    private val progressTicker = object : Runnable {
        override fun run() {
            syncStateToController()
            mainHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_video)

        playerView = findViewById(R.id.player_view)
        topBar = findViewById(R.id.top_bar)
        titleView = findViewById(R.id.video_title)
        errorBox = findViewById(R.id.error_box)
        errorText = findViewById(R.id.error_text)

        findViewById<Button>(R.id.btn_close).setOnClickListener {
            CastController.stop()
            finish()
        }
        findViewById<Button>(R.id.btn_retry).setOnClickListener {
            if (currentUri.isNotBlank()) {
                loadMedia(currentUri, titleView.text?.toString().orEmpty(), autoPlay = true)
            }
        }

        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                topBar.visibility = visibility
            },
        )

        initPlayer()

        val snap = CastController.attach(this)
        val intentUri = intent.getStringExtra(EXTRA_URI).orEmpty()
        val intentTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val targetUri = snap.uri.ifBlank { intentUri }
        val targetTitle = snap.title.ifBlank { intentTitle }

        if (targetUri.isBlank()) {
            finish()
            return
        }
        loadMedia(targetUri, targetTitle, autoPlay = snap.wantPlaying || intentUri.isNotBlank())
        snap.pendingSeekMs?.let { player?.seekTo(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val uri = intent.getStringExtra(EXTRA_URI).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        if (uri.isNotBlank()) {
            loadMedia(uri, title, autoPlay = true)
        }
    }

    override fun onStart() {
        super.onStart()
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.post(progressTicker)
    }

    override fun onStop() {
        mainHandler.removeCallbacks(progressTicker)
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(progressTicker)
        CastController.detach(this)
        playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }

    @OptIn(UnstableApi::class)
    private fun initPlayer() {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
            .setUserAgent(USER_AGENT)

        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpFactory)

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    errorBox.visibility = View.GONE
                }
                syncStateToController()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncStateToController()
            }

            override fun onPlayerError(error: PlaybackException) {
                errorBox.visibility = View.VISIBLE
                val detail = error.cause?.message ?: error.errorCodeName
                errorText.text = getString(R.string.video_error_fmt, detail)
                CastController.updatePlayback("STOPPED", exo.currentPosition, exo.duration.coerceAtLeast(0L))
            }
        })

        player = exo
        playerView.player = exo
    }

    private fun loadMedia(uri: String, title: String, autoPlay: Boolean) {
        currentUri = uri
        titleView.text = title.ifBlank { getString(R.string.dlna_playing) }
        errorBox.visibility = View.GONE

        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(uri))
        if (uri.contains(".m3u8", ignoreCase = true)) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }

        val exo = player ?: return
        exo.setMediaItem(itemBuilder.build())
        exo.prepare()
        exo.playWhenReady = autoPlay
        CastController.updatePlayback("TRANSITIONING", 0L, 0L)
    }

    private fun syncStateToController() {
        val exo = player ?: return
        val dur = exo.duration.let { if (it > 0L) it else 0L }
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val state = when (exo.playbackState) {
            Player.STATE_BUFFERING -> "TRANSITIONING"
            Player.STATE_READY -> if (exo.playWhenReady) "PLAYING" else "PAUSED_PLAYBACK"
            Player.STATE_ENDED -> "STOPPED"
            else -> if (currentUri.isBlank()) "NO_MEDIA_PRESENT" else "STOPPED"
        }
        CastController.updatePlayback(state, pos, dur)
    }

    override fun onCastLoad(uri: String, title: String, autoPlay: Boolean) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                loadMedia(uri, title, autoPlay)
            }
        }
    }

    override fun onCastPlay() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val snap = CastController.snapshot()
            val exo = player ?: return@runOnUiThread
            if (snap.uri.isNotBlank() && snap.uri != currentUri) {
                loadMedia(snap.uri, snap.title, autoPlay = true)
            } else {
                if (exo.playbackState == Player.STATE_IDLE && currentUri.isNotBlank()) {
                    loadMedia(currentUri, titleView.text?.toString().orEmpty(), autoPlay = true)
                } else {
                    if (exo.playbackState == Player.STATE_ENDED) {
                        exo.seekTo(0L)
                    }
                    exo.playWhenReady = true
                    exo.play()
                }
            }
        }
    }

    override fun onCastPause() {
        runOnUiThread {
            player?.pause()
        }
    }

    override fun onCastStop() {
        runOnUiThread {
            player?.stop()
            finish()
        }
    }

    override fun onCastSeek(positionMs: Long) {
        runOnUiThread {
            player?.seekTo(positionMs)
        }
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }
}
