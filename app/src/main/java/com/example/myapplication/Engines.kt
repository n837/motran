package com.example.myapplication

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log

/**
 * 음성 인식(Whisper)·번역(Hy-MT3) 모델을 앱이 켜져 있는 동안 한 번만 불러 두고 재사용.
 * 영상을 새로 열 때마다 1GB가 넘는 모델을 다시 읽지 않아 시작이 빨라진다.
 * 메모리가 부족하다는 신호가 오면 사용 중이 아닐 때 내려놓는다.
 */
object Engines {
    private const val TAG = "Engines"
    private val lock = Object()
    private var whisper = 0L; private var whisperKey = ""
    private var llm = 0L; private var llmKey = ""
    private var vad = 0L
    private var users = 0
    private var registered = false

    /** 인식·번역에 쓸 CPU 코어 수 (두 작업이 동시에 돌아가므로 각각 절반 정도) */
    /** 인식(Whisper)은 가벼워서 고성능 코어 절반, 번역(Hy-MT3)은 무거워서 최대 4개 (S25: 4+4, S21: 2+4) */
    fun whisperThreads(): Int = (bigCores / 2).coerceIn(2, 4)
    fun llmThreads(): Int = bigCores.coerceIn(2, 4)
    fun threads(): Int = llmThreads()

    private val bigCores: Int by lazy {
        val n = Runtime.getRuntime().availableProcessors()
        val freqs = (0 until n).mapNotNull { i ->
            runCatching { java.io.File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        }
        val big = if (freqs.size == n && freqs.isNotEmpty()) {
            val max = freqs.max(); freqs.count { it >= max * 0.8 }
        } else n / 2
        Log.i(TAG, "코어 ${n}개 중 고성능 ${big}개")
        big
    }

    class Handles(val whisper: Long, val llm: Long, val vad: Long)

    /** 모델을 가져옴(필요하면 불러옴). 다 쓰면 release() */
    fun acquire(ctx: Context, onStatus: (String) -> Unit): Handles? { synchronized(lock) {
        register(ctx)
        val wFile = Models.whisperFile(ctx)
        if (whisper == 0L || whisperKey != wFile.absolutePath) {
            if (whisper != 0L && users == 0) { WhisperLib.freeContext(whisper); whisper = 0L }
            onStatus("음성 인식 모델 불러오는 중…")
            whisper = WhisperLib.initContext(wFile.absolutePath)
            whisperKey = wFile.absolutePath
        }
        if (whisper == 0L) return null

        if (vad == 0L && Models.vadFile(ctx).exists()) vad = WhisperLib.vadInit(Models.vadFile(ctx).absolutePath)

        val wantLlm = Models.engine(ctx) == Models.Engine.HYMT && Models.hymtFile(ctx).exists()
        val lKey = if (wantLlm) Models.hymtFile(ctx).absolutePath else ""
        if (llmKey != lKey && users == 0) {
            if (llm != 0L) { com.example.llm.LlamaLib.free(llm); llm = 0L }
            if (wantLlm) {
                onStatus("번역 모델 불러오는 중…")
                llm = com.example.llm.LlamaLib.load(lKey, llmThreads(), ctx.applicationInfo.nativeLibraryDir, Models.isLowMemory(ctx))
            }
            llmKey = lKey
        }
        users++
        return Handles(whisper, if (wantLlm) llm else 0L, vad)
    } }

    fun release() { synchronized(lock) { users = maxOf(0, users - 1) } }

    /** 사용 중이 아닐 때 모델을 메모리에서 내림 */
    fun freeIfIdle() { synchronized(lock) {
        if (users > 0) return
        if (whisper != 0L) { WhisperLib.freeContext(whisper); whisper = 0L; whisperKey = "" }
        if (llm != 0L) { com.example.llm.LlamaLib.free(llm); llm = 0L; llmKey = "" }
        if (vad != 0L) { WhisperLib.vadFree(vad); vad = 0L }
        Log.i(TAG, "모델 내려놓음 (메모리 확보)")
    } }

    private fun register(ctx: Context) {
        if (registered) return
        registered = true
        ctx.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // 앱이 백그라운드로 가거나 메모리가 부족하면 내려놓음
                if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) freeIfIdle()
            }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Java") override fun onLowMemory() = freeIfIdle()
        })
    }
}
