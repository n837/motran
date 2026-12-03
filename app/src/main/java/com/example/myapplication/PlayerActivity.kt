package com.example.myapplication

import android.content.Intent
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Build
import android.util.Rational
import android.content.pm.ActivityInfo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.VideoSize
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

/**
 * 앱 플레이어: 사이트 영상을 재생하면서, 미리 처리된 자막을 재생 시간에 맞춰 표시 (지연 없음).
 * 처음 시작할 때만 자막을 몇 초 미리 준비하고, 보는 도중에는 영상을 멈추지 않는다.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_UA = "ua"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_HEADERS = "headers"   // 브라우저가 실제로 보낸 요청 헤더 ("이름\n값" 목록)
        private const val START_LEAD_MS = 6_000L   // 처음 재생 전에 준비해 둘 자막 분량
    }

    private lateinit var player: ExoPlayer
    private lateinit var subtitler: LookaheadSubtitler
    private lateinit var subtitle: TextView
    private lateinit var status: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var waiting = true          // 자막 준비 때문에 앱이 멈춘 상태
    @Volatile private var mainPos = 0L
    @Volatile private var statusText = ""
    private var noSubNote = ""
    private lateinit var playerView: PlayerView
    private var landscape = false
    private var shownText: String? = null
    private val toggleBtn by lazy { findViewById<TextView>(R.id.rotateButton) }
    private var videoW = 16; private var videoH = 9
    private var inPip = false
    private var autoRotated = false
    private var noSubUntil = 0L
    private var liveNoted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)


        subtitle = findViewById(R.id.subtitleText)
        setupSubtitleDrag()
        // 자막 모양 (메인 화면 설정)
        subtitle.textSize = Models.subSize(this).toFloat()
        subtitle.setBackgroundColor(android.graphics.Color.argb(Models.subBg(this) * 255 / 100, 0, 0, 0))
        status = findViewById(R.id.statusText)

        val url = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        val headers = mutableMapOf<String, String>()
        // 브라우저가 그 영상을 받을 때 보낸 헤더(Referer·Origin 등)를 그대로 사용 — 사이트 검사 통과용
        intent.getStringArrayListExtra(EXTRA_HEADERS)?.forEach { kv ->
            val k = kv.substringBefore('\n'); val v = kv.substringAfter('\n')
            if (k.lowercase() !in setOf("range", "accept-encoding", "host", "content-length", "connection", "user-agent"))
                headers[k] = v
        }
        if (headers.keys.none { it.equals("Referer", true) })
            intent.getStringExtra(EXTRA_REFERER)?.takeIf { it.isNotEmpty() }?.let { headers["Referer"] = it }
        if (headers.keys.none { it.equals("Origin", true) })
            headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.let { ref ->
                val u = android.net.Uri.parse(ref)
                if (u.scheme != null && u.host != null) headers["Origin"] = "${u.scheme}://${u.host}"
            }
        intent.getStringExtra(EXTRA_COOKIE)?.takeIf { it.isNotEmpty() }?.let { headers["Cookie"] = it }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(intent.getStringExtra(EXTRA_UA))
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(headers)
        // 인터넷 영상 + 폰에 저장된 영상(content://, file://) 모두
        val dsf = androidx.media3.datasource.DefaultDataSource.Factory(this, http)

        val item = MediaItem.Builder().setUri(url).apply {
            when {
                url.contains(".m3u8", true) -> setMimeType(MimeTypes.APPLICATION_M3U8)
                url.contains(".mpd", true) -> setMimeType(MimeTypes.APPLICATION_MPD)
            }
        }.build()

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsf))
            .build()
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        playerView = findViewById(R.id.playerView)
        playerView.player = player
        // 컨트롤 바의 전체화면 버튼 = 가로모드 전환
        playerView.setFullscreenButtonClickListener { full -> setLandscape(full) }
        toggleBtn.setOnClickListener { setLandscape(!landscape) }
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { vis ->
            toggleBtn.visibility = if (inPip) View.GONE else vis
        })
        // 가로모드에서 뒤로가기는 먼저 세로로 돌아옴
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (landscape) setLandscape(false) else finish()
            }
        })
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = false
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) subtitler.onUserSeek(new.positionMs)
            }
            override fun onPlayerError(error: PlaybackException) {
                statusText = "이 영상은 앱 플레이어로 재생할 수 없습니다 (보호된 영상이거나 주소가 다를 수 있음)\n${LookaheadSubtitler.httpReason(error)}"
            }
            // 가로로 긴 영상이면 처음 한 번 자동으로 가로모드
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) {
                    videoW = (size.width * size.pixelWidthHeightRatio).toInt(); videoH = size.height
                    updatePipParams()
                }
                if (!autoRotated && size.width > 0 && size.height > 0) {
                    autoRotated = true
                    if (size.width * size.pixelWidthHeightRatio > size.height) setLandscape(true)
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePipParams()
                if (isPlaying) waiting = false
            }
        })

        subtitler = LookaheadSubtitler(this, item, dsf, { mainPos }, { s -> statusText = s }) { reason ->
            // 자막용 소리를 못 가져와도 영상은 자막 없이 바로 재생
            ui.post {
                statusText = ""
                noSubNote = "자막을 만들 수 없어 자막 없이 재생합니다 ($reason)"
                noSubUntil = System.currentTimeMillis() + 6000
                if (waiting) { waiting = false; player.play() }
            }
        }
        subtitler.start(0)
        ui.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            val pos = player.currentPosition
            mainPos = pos
            val text = subtitler.cueAt(pos)
            if (text != shownText) { shownText = text; subtitle.text = text ?: ""; fitSubtitle(text ?: "") }
            subtitle.visibility = if (text.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE

            // 처음 시작할 때만 자막을 몇 초 미리 준비하고 재생.
            // 보는 도중에는 자막이 늦어도 영상을 멈추지 않음 (선행 처리기가 알아서 따라잡음)
            val lead = subtitler.readyUntilMs - pos
            if (subtitler.live && !liveNoted) {
                liveNoted = true
                noSubNote = "생방송이라 자막이 몇 초 늦게 나옵니다"
                noSubUntil = System.currentTimeMillis() + 6000
            }
            // 생방송은 미리 준비할 수 없으므로 모델만 준비되면 바로 재생
            if (waiting && (subtitler.ended || (subtitler.live && subtitler.ready) || (subtitler.ready && lead >= START_LEAD_MS))) {
                player.play()
            }

            val msg = when {
                statusText.startsWith("이 영상은") || statusText.startsWith("Whisper") -> statusText
                System.currentTimeMillis() < noSubUntil -> noSubNote
                waiting && !player.isPlaying -> {
                    val sec = (lead.coerceAtLeast(0) / 1000.0)
                    (if (statusText.isNotEmpty()) statusText else "자막 준비 중…") +
                        " (${"%.1f".format(sec)}/${START_LEAD_MS / 1000}초)"
                }
                else -> ""
            }
            status.text = msg
            status.visibility = if (msg.isEmpty() || inPip) View.GONE else View.VISIBLE
            ui.postDelayed(this, 100)
        }
    }

    override fun onStop() {
        super.onStop()
        player.pause()   // 화면을 완전히 떠나거나 작은 창을 닫으면 멈춤
    }

    override fun onDestroy() {
        ui.removeCallbacks(tick)
        if (::subtitler.isInitialized) subtitler.release()
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    /** 저장된 위치(화면 아래에서 %)로 자막을 놓고, 자막을 끌면 위아래로 옮겨 저장 */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupSubtitleDrag() {
        val parent = subtitle.parent as View
        fun apply(pct: Int) {
            val lp = subtitle.layoutParams as FrameLayout.LayoutParams
            lp.bottomMargin = parent.height * pct / 100
            subtitle.layoutParams = lp
        }
        parent.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) subtitle.post { apply(Models.subtitlePos(this, isLand())) }
        }
        var startY = 0f; var startMargin = 0
        subtitle.setOnTouchListener { v, e ->
            val lp = v.layoutParams as FrameLayout.LayoutParams
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startY = e.rawY; startMargin = lp.bottomMargin }
                MotionEvent.ACTION_MOVE -> {
                    val h = parent.height.coerceAtLeast(1)
                    lp.bottomMargin = (startMargin - (e.rawY - startY)).toInt().coerceIn(0, h * 85 / 100)
                    v.layoutParams = lp
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    Models.setSubtitlePos(this, lp.bottomMargin * 100 / parent.height.coerceAtLeast(1), isLand())
            }
            true
        }
    }

    /** 가로모드: 기기를 어느 쪽으로 눕혀도 가로로, 상태·내비게이션 바는 숨김 (화면 가장자리를 쓸어내리면 잠시 보임) */
    private fun setLandscape(on: Boolean) {
        landscape = on
        requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                               else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else c.show(WindowInsetsCompat.Type.systemBars())
        playerView.setFullscreenButtonState(on)
        toggleBtn.text = if (on) "세로로 보기" else "가로로 보기"
    }

    // ── 작은 창(PIP) ───────────────────────────────────────────
    /** 재생 중에 홈 버튼 등으로 나가면 자동으로 작은 창으로 계속 재생 */
    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !::player.isInitialized) return
        val r = Rational(videoW, videoH).let {
            // 안드로이드가 허용하는 비율 범위(0.42~2.39)로 제한
            val v = it.toFloat()
            when { v > 2.39f -> Rational(239, 100); v < 0.42f -> Rational(42, 100); else -> it }
        }
        val b = PictureInPictureParams.Builder().setAspectRatio(r)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) b.setAutoEnterEnabled(player.isPlaying).setSeamlessResizeEnabled(true)
        runCatching { setPictureInPictureParams(b.build()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 안드로이드 12 미만은 직접 작은 창으로 전환
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S && player.isPlaying)
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(videoW, videoH)).build()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        // 작은 창에서는 조작 버튼·상태 글자를 숨기고 자막 글자를 작게
        playerView.useController = !inPip
        if (inPip) playerView.hideController()
        status.visibility = View.GONE
        toggleBtn.visibility = View.GONE
        fitSubtitle(shownText ?: "")
    }

    private fun isLand() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** 자막이 2줄을 넘으면 글자 크기를 조금씩(최대 30%) 줄여 2줄 안에 맞춤 */
    private fun fitSubtitle(text: String) {
        val base = Models.subSize(this).toFloat() * (if (inPip) 0.6f else 1f)
        subtitle.textSize = base
        if (text.isEmpty()) return
        val parent = subtitle.parent as View
        val lp = subtitle.layoutParams as FrameLayout.LayoutParams
        val width = parent.width - lp.leftMargin - lp.rightMargin - subtitle.paddingLeft - subtitle.paddingRight
        if (width <= 0) return
        val paint = android.text.TextPaint(subtitle.paint)
        var sp = base
        while (sp > base * 0.7f) {
            paint.textSize = sp * resources.displayMetrics.scaledDensity
            val lines = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, width).build().lineCount
            if (lines <= 2) break
            sp -= 1f
        }
        subtitle.textSize = sp
    }
}
