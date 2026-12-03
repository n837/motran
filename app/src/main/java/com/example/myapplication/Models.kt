package com.example.myapplication

import android.content.Context
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 무료·온디바이스 모델과 설정 관리 (전부 폰 안에서 동작)
 * - Whisper(whisper.cpp) 음성 인식: base / small
 * - 번역: Hy-MT3-1.8B(Tencent, Apache-2.0, 번역 전용 LLM) 기본, ML Kit은 예비용
 */
object Models {
    private const val PREFS = "settings"

    // ── Whisper ──
    enum class Whisper(val file: String, val label: String) {
        BASE("ggml-base-q5_1.bin", "base (약 60MB, 빠름)"),
        SMALL("ggml-small-q5_1.bin", "small (약 190MB, 더 정확)")
    }
    private const val WHISPER_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

    /** 처음엔 기기에 맞게: 메모리 넉넉한 기기(S25 등)는 더 정확한 small, 작은 기기(S21)는 빠른 base */
    fun selected(ctx: Context): Whisper =
        Whisper.valueOf(prefs(ctx).getString("whisper", null)
            ?: (if (isLowMemory(ctx)) Whisper.BASE else Whisper.SMALL).name)
    fun select(ctx: Context, w: Whisper) = prefs(ctx).edit().putString("whisper", w.name).apply()
    fun whisperFile(ctx: Context, w: Whisper = selected(ctx)) = File(ctx.filesDir, w.file)

    // ── 영상 언어 ──
    enum class Lang(val code: String, val label: String) { JA("ja", "일본어"), EN("en", "영어") }
    fun lang(ctx: Context): Lang =
        runCatching { Lang.valueOf(prefs(ctx).getString("lang", Lang.JA.name)!!) }.getOrDefault(Lang.JA)
    fun setLang(ctx: Context, l: Lang) = prefs(ctx).edit().putString("lang", l.name).apply()

    // ── 자막 모양 ──
    fun subSize(ctx: Context): Int = prefs(ctx).getInt("subSize", 20)          // sp
    fun setSubSize(ctx: Context, v: Int) = prefs(ctx).edit().putInt("subSize", v).apply()
    fun subBg(ctx: Context): Int = prefs(ctx).getInt("subBg", 60)              // 배경 진하기 %
    fun setSubBg(ctx: Context, v: Int) = prefs(ctx).edit().putInt("subBg", v).apply()

    // ── 말소리 감지(Silero VAD, 약 0.9MB) ──
    private const val VAD_FILE = "ggml-silero-v5.1.2.bin"
    private const val VAD_URL = "https://huggingface.co/ggml-org/whisper-vad/resolve/main/$VAD_FILE"
    fun vadFile(ctx: Context) = File(ctx.filesDir, VAD_FILE)

    // ── 번역 엔진 ──
    enum class Engine(val label: String) { HYMT("Hy-MT3 1.8B"), MLKIT("ML Kit") }
    const val HYMT_FILE = "Hy-MT3-1.8B-Q4_K_M.gguf"
    private const val HYMT_URL = "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/resolve/main/$HYMT_FILE"

    fun engine(ctx: Context): Engine =
        runCatching { Engine.valueOf(prefs(ctx).getString("engine", Engine.HYMT.name)!!) }.getOrDefault(Engine.HYMT)
    fun selectEngine(ctx: Context, e: Engine) = prefs(ctx).edit().putString("engine", e.name).apply()
    fun hymtFile(ctx: Context) = File(ctx.filesDir, HYMT_FILE)

    // ── 말투 ──
    enum class Style(val label: String, val instruction: String?) {
        AUTO("자동", null),
        POLITE("존댓말", "natural spoken Korean subtitles in the polite 해요체 style"),
        CASUAL("반말", "natural spoken Korean subtitles in casual 반말 style")
    }
    fun style(ctx: Context): Style =
        runCatching { Style.valueOf(prefs(ctx).getString("style", Style.AUTO.name)!!) }.getOrDefault(Style.AUTO)
    fun selectStyle(ctx: Context, s: Style) = prefs(ctx).edit().putString("style", s.name).apply()

    // ── 저지연 모드: 2초 단위로 바로 번역해 표시 (기본 켜짐) ──
    /** 자막 위치: 화면 아래쪽에서부터의 높이(화면 높이의 %, 0~85) */
    fun subtitlePos(ctx: Context, landscape: Boolean = false): Int =
        prefs(ctx).getInt(if (landscape) "subtitlePosLand" else "subtitlePos", if (landscape) 6 else 8)
    fun setSubtitlePos(ctx: Context, pct: Int, landscape: Boolean = false) =
        prefs(ctx).edit().putInt(if (landscape) "subtitlePosLand" else "subtitlePos", pct.coerceIn(0, 85)).apply()
    fun prefsOf(ctx: Context) = prefs(ctx)

    fun lowLatency(ctx: Context): Boolean = prefs(ctx).getBoolean("lowLatency", true)
    fun setLowLatency(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("lowLatency", on).apply()

    // ── 용어집: 한 줄에 "일본어=한국어" ──
    fun glossaryText(ctx: Context): String = prefs(ctx).getString("glossary", "")!!
    fun saveGlossary(ctx: Context, text: String) = prefs(ctx).edit().putString("glossary", text).apply()
    fun glossary(ctx: Context): List<Pair<String, String>> =
        glossaryText(ctx).lines().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }

    private val jaKo: Translator by lazy { mlkit(TranslateLanguage.JAPANESE) }
    private val enKo: Translator by lazy { mlkit(TranslateLanguage.ENGLISH) }
    private fun mlkit(src: String) = Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(TranslateLanguage.KOREAN).build())
    /** 예비 번역(ML Kit): 일본어→한국어 */
    val translator: Translator get() = jaKo
    fun translatorFor(l: Lang): Translator = if (l == Lang.EN) enKo else jaKo

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, 0)

    /** 메모리 10GB 미만 기기(S21 8GB 등)는 저메모리 모드로 번역 모델 로드 */
    fun isLowMemory(ctx: Context): Boolean {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        val info = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return info.totalMem < 10L * 1024 * 1024 * 1024
    }

    /** 백그라운드에서 선택된 모델 준비 */
    fun prepare(ctx: Context, onStatus: (String) -> Unit, onDone: (Boolean) -> Unit) {
        Thread {
            try {
                // 예전 실험용 Qwen 모델(1.1GB)이 남아 있으면 정리
                File(ctx.filesDir, "qwen2.5-1.5b-instruct-q4_k_m.gguf").delete()

                val w = selected(ctx)
                if (!whisperFile(ctx, w).exists())
                    download(WHISPER_URL + w.file, whisperFile(ctx, w), "Whisper 모델", onStatus)
                if (!vadFile(ctx).exists())
                    runCatching { download(VAD_URL, vadFile(ctx), "말소리 감지 모델", onStatus) }  // 없으면 소리 크기로 대신 판단
                val eng = engine(ctx)
                if (eng == Engine.HYMT && !hymtFile(ctx).exists())
                    download(HYMT_URL, hymtFile(ctx), "번역 모델 Hy-MT3(약 1.35GB)", onStatus)

                // ML Kit은 예비 번역용으로 항상 준비
                onStatus("예비 번역 모델 준비 중…")
                val lock = Object(); var ok = false
                translatorFor(lang(ctx)).downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener { ok = true; synchronized(lock) { lock.notifyAll() } }
                    .addOnFailureListener { synchronized(lock) { lock.notifyAll() } }
                synchronized(lock) { if (!ok) lock.wait(180_000) }
                if (!ok && eng == Engine.MLKIT) {
                    onStatus("번역 모델 다운로드 실패 — 인터넷 연결 확인"); onDone(false); return@Thread
                }
                onStatus("준비 완료 — Whisper ${w.label} / 번역 ${eng.label}")
                onDone(true)
            } catch (e: Exception) {
                onStatus("모델 준비 실패: ${e.message}")
                onDone(false)
            }
        }.start()
    }

    private fun download(url: String, dest: File, name: String, onStatus: (String) -> Unit) {
        val tmp = File(dest.path + ".part")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15000; conn.readTimeout = 30000
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                var done = 0L; var last = -1
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    val pct = if (total > 0) (done * 100 / total).toInt() else (done / 1_000_000).toInt()
                    if (pct != last) {
                        last = pct
                        onStatus("$name 다운로드 중… " + if (total > 0) "$pct%" else "${pct}MB")
                    }
                }
            }
        }
        if (total > 0 && tmp.length() != total) { tmp.delete(); throw java.io.IOException("$name 다운로드가 중간에 끊겼습니다") }
        tmp.renameTo(dest)
    }
}
