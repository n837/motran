package com.example.llm

/** llama.cpp(JNI) 얇은 래퍼 */
object LlamaLib {
    init { System.loadLibrary("llamajni") }

    /** 생성 중간 결과를 받는 콜백 (UTF-8 바이트) */
    fun interface Listener { fun onBytes(bytes: ByteArray) }

    /**
     * libDir: 앱 네이티브 라이브러리 폴더 (기기별 최적 CPU 백엔드를 여기서 찾음)
     * lowMemory: true면 가중치를 RAM에 복사하지 않음 (8GB 이하 기기용)
     */
    external fun load(modelPath: String, threads: Int, libDir: String, lowMemory: Boolean): Long
    external fun free(engine: Long)
    private external fun generate(engine: Long, userMessage: ByteArray, maxTokens: Int, listener: Listener?): ByteArray

    fun generateText(engine: Long, userMessage: String, maxTokens: Int, onPartial: ((String) -> Unit)? = null): String {
        val l = onPartial?.let { cb -> Listener { b -> cb(String(b, Charsets.UTF_8).trimEnd('\uFFFD')) } }
        return String(generate(engine, userMessage.toByteArray(Charsets.UTF_8), maxTokens, l), Charsets.UTF_8)
    }
}
