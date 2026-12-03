package com.example.myapplication

import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** 이용약관 / 오픈소스 라이선스 보기 (앱 안의 문서를 그대로 표시) */
class LegalActivity : AppCompatActivity() {
    companion object { const val EXTRA_DOC = "doc" }   // "terms.md" 또는 "licenses.md"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val doc = intent.getStringExtra(EXTRA_DOC) ?: "terms.md"
        val text = runCatching { assets.open(doc).bufferedReader().readText() }.getOrDefault("문서를 열 수 없습니다.")
        val tv = TextView(this).apply {
            setText(text); setTextIsSelectable(true); textSize = 13f
            val p = (16 * resources.displayMetrics.density).toInt(); setPadding(p, p, p, p)
        }
        val sv = ScrollView(this).apply { addView(tv) }
        setContentView(sv)
        ViewCompat.setOnApplyWindowInsetsListener(sv) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars()); v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        title = if (doc == "terms.md") "이용약관" else "오픈소스 라이선스"
    }
}
