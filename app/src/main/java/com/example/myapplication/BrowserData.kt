package com.example.myapplication

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 앱 브라우저의 즐겨찾기·방문 기록·광고 차단 */
object BrowserData {
    data class Page(val title: String, val url: String)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("browser", 0)

    private fun load(ctx: Context, key: String): MutableList<Page> = runCatching {
        val a = JSONArray(prefs(ctx).getString(key, "[]"))
        MutableList(a.length()) { a.getJSONObject(it).let { o -> Page(o.optString("t"), o.getString("u")) } }
    }.getOrDefault(mutableListOf())

    private fun save(ctx: Context, key: String, list: List<Page>) {
        val a = JSONArray(); list.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url)) }
        prefs(ctx).edit().putString(key, a.toString()).apply()
    }

    fun bookmarks(ctx: Context) = load(ctx, "bookmarks")
    fun isBookmarked(ctx: Context, url: String) = bookmarks(ctx).any { it.url == url }
    /** 있으면 지우고 없으면 추가. 추가됐으면 true */
    fun toggleBookmark(ctx: Context, title: String, url: String): Boolean {
        val l = bookmarks(ctx)
        val had = l.removeAll { it.url == url }
        if (!had) l.add(0, Page(title.ifBlank { url }, url))
        save(ctx, "bookmarks", l)
        return !had
    }

    fun history(ctx: Context) = load(ctx, "history")
    fun addHistory(ctx: Context, title: String, url: String) {
        if (!url.startsWith("http")) return
        val l = history(ctx)
        l.removeAll { it.url == url }
        l.add(0, Page(title.ifBlank { url }, url))
        save(ctx, "history", l.take(100))
    }
    fun clearHistory(ctx: Context) = save(ctx, "history", emptyList())

    fun adBlock(ctx: Context) = prefs(ctx).getBoolean("adblock", false)
    fun useCache(ctx: Context) = prefs(ctx).getBoolean("useCache", true)
    fun setUseCache(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("useCache", on).apply()
    fun setAdBlock(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("adblock", on).apply()
    fun desktop(ctx: Context) = prefs(ctx).getBoolean("desktop", false)
    fun setDesktop(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("desktop", on).apply()
    fun textZoom(ctx: Context) = prefs(ctx).getInt("textZoom", 100)
    fun setTextZoom(ctx: Context, v: Int) = prefs(ctx).edit().putInt("textZoom", v).apply()
    fun thirdPartyCookies(ctx: Context) = prefs(ctx).getBoolean("thirdCookies", true)
    fun setThirdPartyCookies(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("thirdCookies", on).apply()
    fun homePage(ctx: Context) = prefs(ctx).getString("home", null) ?: "https://www.google.com"
    fun setHomePage(ctx: Context, url: String) = prefs(ctx).edit().putString("home", url).apply()

    /** 대표적인 광고·추적 서버 (주소 끝이 이 이름이면 막음) */
    private val adHosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "google-analytics.com", "googletagservices.com", "adnxs.com", "taboola.com", "outbrain.com",
        "criteo.com", "criteo.net", "popads.net", "popcash.net", "propellerads.com", "exoclick.com",
        "exdynsrv.com", "juicyads.com", "trafficjunky.net", "adsterra.com", "adsco.re", "hilltopads.net",
        "onclickads.net", "mgid.com", "revcontent.com", "amazon-adsystem.com", "scorecardresearch.com",
        "adcolony.com", "applovin.com", "unityads.unity3d.com", "moatads.com", "pubmatic.com",
        "rubiconproject.com", "openx.net", "smartadserver.com", "yieldmo.com", "media.net",
        "ad.daum.net", "adfit.kakao.com", "displayad.naver.com", "veta.naver.com"
    )

    fun isAd(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return adHosts.any { h == it || h.endsWith(".$it") }
    }
}
