package com.example.myapplication

import android.content.Context
import com.google.android.gms.tasks.Tasks

/**
 * 번역 비교 테스트: 예문 일본어 문장을
 * Hy-MT3와 ML Kit으로 각각 번역해 결과와 걸린 시간을 보여준다.
 * (영상 재생 없이 번역 품질·속도만 확인하는 용도)
 */
object TranslationBench {
    val samples = listOf(
        "今日はとても良い天気ですね。",
        "駅までの道を教えていただけますか?",
        "この映画は子供から大人まで楽しめます。",
        "明日の会議は午後三時からに変更になりました。",
        "週末は友達と一緒に新しいカフェに行く予定です。"
    )

    fun run(ctx: Context, onUpdate: (String) -> Unit) {
        Thread {
            val out = StringBuilder("[번역 비교 테스트]\n")
            fun log(s: String) { out.append(s).append("\n"); onUpdate(out.toString()) }
            val file = Models.hymtFile(ctx)
            if (!file.exists()) { log("Hy-MT3 모델이 없습니다. 번역 엔진을 Hy-MT3로 선택해 먼저 받아주세요."); return@Thread }
            Engines.freeIfIdle()   // 영상용으로 들고 있던 모델은 내려놓고 (메모리 두 배 사용 방지)
            log("Hy-MT3 불러오는 중…")
            val t0 = System.currentTimeMillis()
            val llm = com.example.llm.LlamaLib.load(file.absolutePath, Engines.threads(), ctx.applicationInfo.nativeLibraryDir, Models.isLowMemory(ctx))
            if (llm == 0L) { log("Hy-MT3 로드 실패"); return@Thread }
            log("로드 ${System.currentTimeMillis() - t0}ms\n")
            val glossary = Models.glossary(ctx)
            val style = Models.style(ctx)
            val history = ArrayDeque<String>()
            for (ja in samples) {
                log("원문: $ja")
                val t1 = System.currentTimeMillis()
                val ko = runCatching { HymtPrompt.translate(llm, ja, history.toList(), glossary, style) }
                    .getOrElse { "(오류: ${it.message})" }
                log("Hy-MT3 (${System.currentTimeMillis() - t1}ms): $ko")
                val t2 = System.currentTimeMillis()
                val mk = runCatching { Tasks.await(Models.translator.translate(ja)) }.getOrElse { "(오류)" }
                log("ML Kit (${System.currentTimeMillis() - t2}ms): $mk\n")
                history.addLast(ja); while (history.size > 1) history.removeFirst()
            }
            com.example.llm.LlamaLib.free(llm)
            log("끝")
        }.start()
    }
}
