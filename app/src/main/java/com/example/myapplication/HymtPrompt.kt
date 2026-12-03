package com.example.myapplication

/** Hy-MT3 공식 프롬프트 형식(배경 정보 + 용어 + 말투)으로 번역 */
object HymtPrompt {
    /** Hy-MT3 공식 순서: (앞 문장 배경) (용어) 지시문 + 원문. 지시문을 앞으로 옮기면 머리말까지 번역해 버려서 이 순서를 유지 */
    fun build(ja: String, history: List<String>, glossary: List<Pair<String, String>>, style: Models.Style): String {
        val sb = StringBuilder()
        if (history.isNotEmpty()) {
            sb.append("[Background Information]\n").append(history.joinToString("\n")).append("\n\n")
        }
        val terms = glossary.filter { ja.contains(it.first) }
        if (terms.isNotEmpty()) {
            sb.append("Reference the following translations:\n")
            terms.forEach { sb.append(it.first).append(" translates to ").append(it.second).append("\n") }
            sb.append("\n")
        }
        sb.append(if (history.isNotEmpty())
            "Please translate the following text into Korean, taking the provided background information into consideration."
        else "Translate the following text into Korean.")
        style.instruction?.let { sb.append(" The translation style must strictly conform to [").append(it).append("].") }
        sb.append(" Note that you must ONLY output the translated result without any additional explanation:\n")
        if (history.isNotEmpty()) sb.append("[Source Text]\n")
        sb.append(ja)
        return sb.toString()
    }

    fun translate(llm: Long, ja: String, history: List<String>, glossary: List<Pair<String, String>>,
                  style: Models.Style, onPartial: ((String) -> Unit)? = null): String =
        clean(com.example.llm.LlamaLib.generateText(llm, build(ja, history, glossary, style), 96,
            onPartial?.let { cb -> { p: String -> cb(clean(p)) } }))

    private fun clean(s: String) = s.trim().removePrefix("[Translation]").trim().trim('"', '「', '」')
}
