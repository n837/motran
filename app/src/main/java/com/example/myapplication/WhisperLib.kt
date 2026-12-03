package com.example.myapplication

/** whisper.cpp(JNI) 얇은 래퍼 */
object WhisperLib {
    init { System.loadLibrary("whisperjni") }

    external fun initContext(modelPath: String): Long
    external fun freeContext(ctx: Long)
    private external fun transcribe(ctx: Long, samples: FloatArray, threads: Int, lang: String, initialPrompt: String): ByteArray

    /** 인식된 구간 (소리 시작 기준 ms) */
    class Seg(val t0: Long, val t1: Long, val text: String)

    fun transcribeSegments(ctx: Long, samples: FloatArray, threads: Int, lang: String, initialPrompt: String = ""): List<Seg> =
        String(transcribe(ctx, samples, threads, lang, initialPrompt), Charsets.UTF_8)
            .split('\n').mapNotNull { line ->
                val p = line.split('\t', limit = 3)
                if (p.size < 3) null else Seg(p[0].toLongOrNull() ?: 0, p[1].toLongOrNull() ?: 0, p[2])
            }

    fun transcribeText(ctx: Long, samples: FloatArray, threads: Int, lang: String, initialPrompt: String = ""): String =
        transcribeSegments(ctx, samples, threads, lang, initialPrompt).joinToString("") { it.text }

    // Silero VAD (말소리 감지)
    external fun vadInit(modelPath: String): Long
    external fun vadFree(vad: Long)
    /** 16kHz 소리 → 32ms(512샘플)마다 말소리 확률 0~1 */
    external fun vadProbs(vad: Long, samples16k: FloatArray): FloatArray
}
