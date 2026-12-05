package com.example.myapplication

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {

    private val pickLocal = LocalVideo.register(this)

    private lateinit var statusText: TextView
    private lateinit var progressBar: com.google.android.material.progressindicator.LinearProgressIndicator
    private var waitingWifi: android.net.ConnectivityManager.NetworkCallback? = null
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var modelStatus = "모델 확인 중…"
    @Volatile private var modelsReady = false

    private val refresh = object : Runnable {
        override fun run() {
            statusText.text = "모델: $modelStatus"
            val pr = Models.progress
            progressBar.visibility = if (pr >= 0) android.view.View.VISIBLE else android.view.View.GONE
            if (pr >= 0) progressBar.setProgressCompat(pr, true)
            ui.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left + 48, systemBars.top + 48, systemBars.right + 48, systemBars.bottom)
            insets
        }

        statusText = findViewById(R.id.statusText)
        progressBar = findViewById(R.id.downloadProgress)
        // 실패했을 때 눌러서 다시 시도
        statusText.setOnClickListener { if (!modelsReady && !modelStatus.contains("다운로드 중")) prepareModels() }

        // Whisper 모델 선택 (S21 개발: base / S25 실사용: small 권장)
        val group = findViewById<RadioGroup>(R.id.modelGroup)
        group.check(if (Models.selected(this) == Models.Whisper.SMALL) R.id.modelSmall else R.id.modelBase)
        group.setOnCheckedChangeListener { _, id ->
            Models.select(this, if (id == R.id.modelSmall) Models.Whisper.SMALL else Models.Whisper.BASE)
            prepareModels()
        }

        // 번역 엔진 선택
        val eg = findViewById<RadioGroup>(R.id.engineGroup)
        eg.check(if (Models.engine(this) == Models.Engine.HYMT) R.id.engineHymt else R.id.engineMlkit)
        eg.setOnCheckedChangeListener { _, id ->
            Models.selectEngine(this, if (id == R.id.engineHymt) Models.Engine.HYMT else Models.Engine.MLKIT)
            prepareModels()
        }

        // 말투
        val sg = findViewById<RadioGroup>(R.id.styleGroup)
        sg.check(when (Models.style(this)) {
            Models.Style.POLITE -> R.id.stylePolite
            Models.Style.CASUAL -> R.id.styleCasual
            else -> R.id.styleAuto
        })
        sg.setOnCheckedChangeListener { _, id ->
            Models.selectStyle(this, when (id) {
                R.id.stylePolite -> Models.Style.POLITE
                R.id.styleCasual -> Models.Style.CASUAL
                else -> Models.Style.AUTO
            })
        }

        // 영상 언어 (일본어/영어): 바꾸면 그 언어용 예비 번역 모델도 준비
        val lg = findViewById<RadioGroup>(R.id.langGroup)
        lg.check(if (Models.lang(this) == Models.Lang.EN) R.id.langEn else R.id.langJa)
        lg.setOnCheckedChangeListener { _, id ->
            Models.setLang(this, if (id == R.id.langEn) Models.Lang.EN else Models.Lang.JA)
            prepareModels()
        }

        // 자막 모양: 글자 크기 12~32sp, 배경 진하기 0~100%
        val sizeLabel = findViewById<TextView>(R.id.sizeLabel)
        val bgLabel = findViewById<TextView>(R.id.bgLabel)
        val sizeSeek = findViewById<SeekBar>(R.id.sizeSeek)
        val bgSeek = findViewById<SeekBar>(R.id.bgSeek)
        val preview = findViewById<TextView>(R.id.subPreview)
        fun applyPreview() {
            val sz = Models.subSize(this); val bg = Models.subBg(this)
            sizeLabel.text = "자막 글자 크기 — ${sz}"
            bgLabel.text = "자막 배경 진하기 — ${bg}%"
            preview.textSize = sz.toFloat()
            preview.setBackgroundColor(android.graphics.Color.argb(bg * 255 / 100, 0, 0, 0))
        }
        sizeSeek.progress = Models.subSize(this) - 12
        bgSeek.progress = Models.subBg(this)
        applyPreview()
        val styleListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (sb === sizeSeek) Models.setSubSize(this@MainActivity, p + 12) else Models.setSubBg(this@MainActivity, p)
                applyPreview()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        }
        sizeSeek.setOnSeekBarChangeListener(styleListener)
        bgSeek.setOnSeekBarChangeListener(styleListener)

        // 자막 위치 (영상 재생 중 자막을 끌어서 옮겨도 같은 값이 바뀜)
        val posLabel = findViewById<TextView>(R.id.posLabel)
        val posSeek = findViewById<SeekBar>(R.id.posSeek)
        fun posText(p: Int) = "자막 위치(세로 화면) — 아래에서 $p%  ·  가로 화면은 재생 중 자막을 끌어서 조정"
        posSeek.progress = Models.subtitlePos(this)
        posLabel.text = posText(posSeek.progress)
        posSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                posLabel.text = posText(p)
                if (fromUser) Models.setSubtitlePos(this@MainActivity, p)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        // 용어집 (고유명사: 인식 힌트 + 번역 지정)
        val ge = findViewById<EditText>(R.id.glossaryEdit)
        ge.setText(Models.glossaryText(this))
        findViewById<Button>(R.id.glossarySave).setOnClickListener {
            Models.saveGlossary(this, ge.text.toString())
            Toast.makeText(this, "용어집 저장됨 (다음 자막 시작부터 적용)", Toast.LENGTH_SHORT).show()
        }

        // 이용약관·라이선스
        fun openDoc(d: String) = startActivity(Intent(this, LegalActivity::class.java).putExtra(LegalActivity.EXTRA_DOC, d))
        findViewById<Button>(R.id.termsButton).setOnClickListener { openDoc("terms.md") }
        findViewById<Button>(R.id.licensesButton).setOnClickListener { openDoc("licenses.md") }
        // 처음 실행: 이용약관 동의 (동의해야 사용)
        val legalPrefs = getSharedPreferences("legal", 0)
        if (!legalPrefs.getBoolean("termsAccepted_v1", false)) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("이용약관 동의")
                .setMessage("이 앱은 시청할 권리가 있는 영상을 이해하도록 돕는 개인용 자막 보조 도구입니다.\n\n" +
                    "• 만든 자막(번역문)을 다른 사람에게 배포·공유하지 마세요 (저작권 침해가 될 수 있음)\n" +
                    "• 불법 복제·불법 스트리밍 시청에 사용하지 마세요\n" +
                    "• 웹사이트 이용약관 준수는 사용자 책임입니다\n" +
                    "• 처음 실행 시 AI 모델(약 1.4~1.6GB)을 Hugging Face에서 내려받습니다\n" +
                    "• 모든 처리는 폰 안에서 이뤄지며 개발자는 어떤 정보도 수집하지 않습니다")
                .setCancelable(false)
                .setPositiveButton("동의") { _, _ -> legalPrefs.edit().putBoolean("termsAccepted_v1", true).apply(); prepareModels() }
                .setNeutralButton("전문 보기") { _, _ -> openDoc("terms.md"); recreate() }
                .setNegativeButton("나가기") { _, _ -> finish() }
                .show()
        }

        // 저장된 자막: 30일 넘은 것은 자동 정리, 버튼으로 전부 지우기
        val cueDir = java.io.File(filesDir, "cues")
        val monthAgo = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        cueDir.listFiles()?.filter { it.lastModified() < monthAgo }?.forEach { it.delete() }
        val clearBtn = findViewById<Button>(R.id.clearCuesButton)
        fun clearLabel() {
            val fs = cueDir.listFiles().orEmpty()
            clearBtn.text = "저장된 자막 지우기 (영상 ${fs.size}개, ${fs.sumOf { it.length() } / 1024}KB)"
        }
        clearLabel()
        clearBtn.setOnClickListener {
            cueDir.listFiles()?.forEach { it.delete() }
            clearLabel()
            Toast.makeText(this, "저장된 자막을 지웠습니다", Toast.LENGTH_SHORT).show()
        }

        // 처음 실행 시 무료 모델(음성 인식 + 번역)을 내려받음 (이용약관 동의 후)
        if (legalPrefs.getBoolean("termsAccepted_v1", false)) prepareModels()

        findViewById<Button>(R.id.localButton).setOnClickListener { pickLocal.launch(LocalVideo.TYPES) }
        findViewById<Button>(R.id.browserButton).setOnClickListener {
            startActivity(Intent(this, BrowserActivity::class.java))
        }

        // 번역 비교 테스트 (자막이 꺼진 상태에서 실행)
        val benchText = findViewById<TextView>(R.id.benchText)
        findViewById<Button>(R.id.benchButton).setOnClickListener {
            TranslationBench.run(this) { text ->
                ui.post { benchText.text = text }
                android.util.Log.i("TranslationBench", text.lines().lastOrNull { it.isNotBlank() } ?: "")
            }
        }
    }

    private fun prepareModels(allowMobile: Boolean = false) {
        modelsReady = false
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        // 큰 번역 모델(1.35GB)을 모바일 데이터로 받기 전에 물어봄
        if (!allowMobile && Models.needsBigDownload(this) && cm.isActiveNetworkMetered) {
            modelStatus = "번역 모델(약 1.35GB)은 Wi‑Fi에 연결되면 받습니다 — 눌러서 지금 받기"
            statusText.setOnClickListener { askMobileDownload() }
            waitForWifi(cm)
            return
        }
        statusText.setOnClickListener { if (!modelsReady && !modelStatus.contains("다운로드 중")) prepareModels() }
        modelStatus = "모델 확인 중…"
        Models.prepare(this, { modelStatus = it }, { modelsReady = it })
    }

    private fun askMobileDownload() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("모바일 데이터로 받을까요?")
            .setMessage("번역 모델 Hy-MT3는 약 1.35GB입니다. 지금은 모바일 데이터에 연결되어 있어 요금이 나올 수 있습니다.\n\nWi‑Fi에 연결하면 자동으로 받습니다.")
            .setPositiveButton("지금 받기") { _, _ -> stopWaitingWifi(); prepareModels(allowMobile = true) }
            .setNegativeButton("Wi‑Fi 기다리기", null)
            .show()
    }

    private fun waitForWifi(cm: android.net.ConnectivityManager) {
        if (waitingWifi != null) return
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: android.net.Network, caps: android.net.NetworkCapabilities) {
                if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) ui.post {
                    if (waitingWifi != null) { stopWaitingWifi(); prepareModels() }
                }
            }
        }
        waitingWifi = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun stopWaitingWifi() {
        waitingWifi?.let { cb -> runCatching { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
        waitingWifi = null
    }

    override fun onDestroy() { stopWaitingWifi(); super.onDestroy() }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }
}
