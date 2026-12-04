package com.example.myapplication

import android.webkit.CookieManager
import java.net.CookieHandler
import java.net.URI

/**
 * 영상 요청에 쿠키를 붙이는 방법.
 * 쿠키를 고정 헤더로 넣으면 리다이렉트나 다른 서버(CDN 등)로 가는 요청에도 같은 쿠키가 따라가서
 * 엉뚱한 사이트에 로그인 쿠키가 새어 나갈 수 있다.
 * 그래서 요청할 때마다 "그 주소"에 맞는 쿠키만 앱 브라우저(WebView) 쿠키 저장소에서 꺼내 붙인다.
 * 안드로이드의 HttpURLConnection은 리다이렉트로 옮겨 간 주소에도 이 처리를 다시 거친다.
 */
object WebViewCookies : CookieHandler() {

    fun install() {
        if (CookieHandler.getDefault() !== this) CookieHandler.setDefault(this)
    }

    override fun get(uri: URI, requestHeaders: Map<String, List<String>>): Map<String, List<String>> {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return emptyMap()
        val c = runCatching { CookieManager.getInstance().getCookie(uri.toString()) }.getOrNull()
        return if (c.isNullOrEmpty()) emptyMap() else mapOf("Cookie" to listOf(c))
    }

    override fun put(uri: URI, responseHeaders: Map<String, List<String>>) {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        responseHeaders.forEach { (k, v) ->
            if (k != null && (k.equals("Set-Cookie", true) || k.equals("Set-Cookie2", true)))
                v.forEach { cm.setCookie(uri.toString(), it) }
        }
    }
}
