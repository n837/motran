package com.example.myapplication

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 앱 안의 브라우저: 사이트를 열면 페이지에서 영상 주소(m3u8/mpd/mp4 등)를 찾아낸다.
 * "자막과 함께 보기"를 누르면 앱 플레이어로 재생하면서 소리를 미리 처리해 지연 없는 자막을 띄운다.
 */
class BrowserActivity : AppCompatActivity() {

    private val pickLocal = LocalVideo.register(this)
    private lateinit var langBtn: Button
    @Volatile private var pageTranslated = false
    private var lastBackAt = 0L

    private lateinit var web: WebView
    private lateinit var urlEdit: EditText
    private lateinit var watch: Button
    private val found = LinkedHashMap<String, String>()   // 영상 주소 → 발견된 페이지 주소
    private val foundHeaders = HashMap<String, Map<String, String>>()
    private val fromTag = HashSet<String>()     // 페이지의 영상 플레이어가 실제로 쓰는 주소  // 영상 주소 → 브라우저가 보낸 요청 헤더

    private val mediaPattern = Regex("""\.(m3u8|mpd|mp4|webm|m4v|mov)(\?|#|$)""", RegexOption.IGNORE_CASE)
    // 영상 조각 파일·광고 등은 제외
    private val skipPattern = Regex("""(\.ts|\.m4s|\.aac|/segment|/seg-|doubleclick|googlesyndication|/ads?/|adserver)""", RegexOption.IGNORE_CASE)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.browserRoot)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        web = findViewById(R.id.webView)
        urlEdit = findViewById(R.id.urlEdit)
        watch = findViewById(R.id.watchButton)

        adBlock = BrowserData.adBlock(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "SubtitleBridge")
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            // 페이지가 불러오는 모든 요청을 살펴 영상 주소를 찾음
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                // 광고 차단: 광고 서버 요청은 빈 응답으로
                if (adBlock && BrowserData.isAd(request.url.host))
                    return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                consider(request.url.toString(), headers = request.requestHeaders ?: emptyMap())
                return null
            }

            override fun onPageFinished(view: WebView, url: String) {
                urlEdit.setText(url)
                BrowserData.addHistory(this@BrowserActivity, view.title ?: "", url)
                // <video> 태그의 주소도 확인 (몇 초 간격으로 반복)
                view.evaluateJavascript(SCAN_JS, null)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                pageTranslated = false
                synchronized(found) { found.clear(); foundHeaders.clear(); fromTag.clear() }
                runOnUiThread { updateButton() }
            }
        }

        findViewById<Button>(R.id.goButton).setOnClickListener { go() }
        urlEdit.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_GO) { go(); true } else false }
        watch.setOnClickListener { chooseAndPlay() }
        findViewById<Button>(R.id.menuButton).setOnClickListener { showMenu() }
        // 영상 언어 바로 바꾸기 (日 ↔ EN)
        langBtn = findViewById(R.id.langButton)
        updateLangBtn()
        langBtn.setOnClickListener {
            val l = if (Models.lang(this) == Models.Lang.JA) Models.Lang.EN else Models.Lang.JA
            Models.setLang(this, l)
            updateLangBtn()
            Models.translatorFor(l).downloadModelIfNeeded()     // 예비 번역 모델 미리 준비
            android.widget.Toast.makeText(this, "영상 언어: ${l.label} (다음에 여는 영상부터)", android.widget.Toast.LENGTH_SHORT).show()
        }

        // 번역 설정 화면으로 나가기는 '설정' 버튼으로만
        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        // 뒤로가기 = 브라우저 이전 페이지 (첫 페이지에서는 나가지 않음)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) { web.goBack(); return }
                val now = System.currentTimeMillis()
                if (now - lastBackAt < 2000) {
                    startActivity(Intent(this@BrowserActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                } else {
                    lastBackAt = now
                    android.widget.Toast.makeText(this@BrowserActivity,
                        "한 번 더 누르면 설정 화면으로 갑니다", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        })

        web.loadUrl(intent.getStringExtra("url") ?: "https://www.google.com")

    }

    @Volatile private var adBlock = true

    /** ★ 버튼: 즐겨찾기 추가/삭제, 즐겨찾기·방문 기록 열기, 광고 차단 켜기/끄기 */
    private fun showMenu() {
        val url = web.url ?: ""
        val marked = BrowserData.isBookmarked(this, url)
        val items = arrayOf(
            if (marked) "★ 즐겨찾기에서 빼기" else "☆ 이 페이지 즐겨찾기",
            "즐겨찾기 목록",
            "방문 기록",
            if (adBlock) "광고 차단 끄기 (지금 켜짐)" else "광고 차단 켜기 (지금 꺼짐)",
            if (pageTranslated) "페이지 원문으로 되돌리기" else "이 페이지 한국어로 번역",
            "영상 언어 바꾸기 (지금 ${Models.lang(this).label})",
            "내 폰에 저장된 영상 열기"
        )
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> {
                    val added = BrowserData.toggleBookmark(this, web.title ?: url, url)
                    android.widget.Toast.makeText(this, if (added) "즐겨찾기에 추가했습니다" else "즐겨찾기에서 뺐습니다",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
                1 -> showPages("즐겨찾기", BrowserData.bookmarks(this), canDelete = true)
                2 -> showPages("방문 기록", BrowserData.history(this), canDelete = false)
                3 -> {
                    adBlock = !adBlock; BrowserData.setAdBlock(this, adBlock)
                    web.reload()
                }
                4 -> if (pageTranslated) {
                    web.evaluateJavascript("window.__tr && window.__tr.restore()", null); pageTranslated = false
                } else translatePage()
                5 -> langBtn.performClick()
                6 -> pickLocal.launch(LocalVideo.TYPES)
            }
        }.show()
    }

    private fun showPages(title: String, list: List<BrowserData.Page>, canDelete: Boolean) {
        if (list.isEmpty()) {
            android.widget.Toast.makeText(this, "$title 이(가) 비어 있습니다", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        val labels = list.map { it.title.take(40) + "\n" + it.url.removePrefix("https://").take(50) }.toTypedArray()
        val b = AlertDialog.Builder(this).setTitle(title)
            .setItems(labels) { _, i -> web.loadUrl(list[i].url) }
        if (!canDelete) b.setNeutralButton("기록 지우기") { _, _ -> BrowserData.clearHistory(this) }
        b.show()
    }

    private fun updateLangBtn() { langBtn.text = if (Models.lang(this) == Models.Lang.JA) "日" else "EN" }

    // ── 페이지 번역: 화면의 글을 한국어로 (빠른 ML Kit, 폰 안에서) ──────────
    private fun translatePage() {
        pageTranslated = true
        android.widget.Toast.makeText(this, "페이지를 한국어로 번역하는 중… (Google 번역 · 폰 안에서 처리)", android.widget.Toast.LENGTH_SHORT).show()
        web.evaluateJavascript(TRANSLATE_JS, null)
    }

    /**
     * 글 조각마다 언어를 보고(가나·한자 → 일본어, 영문 → 영어) 번역해서 페이지에 다시 넣음.
     * 한 묶음(30개)을 한꺼번에 번역 요청하고 끝나는 대로 바로 화면에 반영 (Google 번역 ML Kit, 폰 안에서)
     */
    private fun translateBatch(json: String) = Thread {
        val arr = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return@Thread
        val tasks = ArrayList<com.google.android.gms.tasks.Task<String>>()
        for (k in 0 until arr.length()) {
            val item = arr.getJSONArray(k)
            val idx = item.getInt(0); val text = item.getString(1)
            val ja = text.any { it in '぀'..'ヿ' || it in '一'..'鿿' }
            val en = !ja && text.count { it in 'a'..'z' || it in 'A'..'Z' } >= 2
            if (!ja && !en) continue
            val tr = Models.translatorFor(if (ja) Models.Lang.JA else Models.Lang.EN)
            runCatching { com.google.android.gms.tasks.Tasks.await(tr.downloadModelIfNeeded()) }
            val t = tr.translate(text)
            t.addOnSuccessListener { ko ->
                if (pageTranslated) web.evaluateJavascript("window.__tr && window.__tr.apply($idx, ${org.json.JSONObject.quote(ko)})", null)
            }
            tasks += t
        }
        // 다음 묶음은 이 묶음이 끝난 뒤 (폰이 버벅이지 않게)
        runCatching { com.google.android.gms.tasks.Tasks.await(com.google.android.gms.tasks.Tasks.whenAll(tasks)) }
    }.start()

    private fun go() {
        val t = urlEdit.text.toString().trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains('.') && !t.contains(' ') -> "https://$t"
            else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(t, "UTF-8")
        }
        web.loadUrl(url)
    }

    /** fromVideoTag: <video> 태그가 직접 가리키는 주소는 확장자가 없어도 영상으로 인정 */
    private fun consider(url: String, fromVideoTag: Boolean = false, headers: Map<String, String> = emptyMap()) {
        if (!url.startsWith("http")) return
        if (!fromVideoTag && (!mediaPattern.containsMatchIn(url) || skipPattern.containsMatchIn(url))) return
        val page = runCatching { web.url }.getOrNull() ?: ""
        val added = synchronized(found) {
            if (headers.isNotEmpty()) foundHeaders[url] = headers
            if (fromVideoTag) fromTag += url
            if (found.containsKey(url)) false else { found[url] = page; true }
        }
        if (added) runOnUiThread { updateButton() }
    }

    private fun updateButton() {
        val n = synchronized(found) {
            val keys = if (found.keys.any { it in fromTag }) found.keys.filter { it in fromTag } else found.keys.toList()
            keys.map { it.substringBefore('?') }.distinct().size
        }.coerceAtMost(10)
        watch.visibility = if (n > 0) android.view.View.VISIBLE else android.view.View.GONE
        watch.text = if (n > 1) "자막과 함께 보기 ($n)" else "자막과 함께 보기"
    }

    private fun chooseAndPlay() {
        val list = synchronized(found) { found.keys.toList() }
        if (list.isEmpty()) return
        // 플레이어가 쓰는 주소 먼저, 그다음 m3u8(스트리밍 목록) > mpd > 나머지. 같은 파일(물음표 뒤만 다름)은 하나로, 최대 10개
        val tags = synchronized(found) { fromTag.toSet() }
        // 페이지 플레이어가 쓰는 주소가 있으면 그것만 (링크·글에서 찾은 주소는 문서 페이지 등이 섞이기 쉬움)
        val pool = if (list.any { it in tags }) list.filter { it in tags } else list
        val sorted = pool.sortedWith(compareBy<String>({ if (it in tags) 0 else 1 }, {
            when {
                it.contains(".m3u8", true) -> 0
                it.contains(".mpd", true) -> 1
                else -> 2
            }
        })).distinctBy { it.substringBefore('?') }.take(10)
        if (sorted.size == 1) { play(sorted[0]); return }
        val labels = sorted.map { u ->
            val path = android.net.Uri.parse(u).path ?: u
            path.substringAfterLast('/').take(60)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("재생할 영상 선택")
            .setItems(labels) { _, i -> play(sorted[i]) }
            .show()
    }

    private fun play(mediaUrl: String) {
        val page = synchronized(found) { found[mediaUrl] } ?: web.url ?: ""
        // 사이트에서 재생 중인 영상은 멈춤 (소리가 겹치지 않게)
        web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(v=>v.pause())", null)
        startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_URL, mediaUrl)
            .putExtra(PlayerActivity.EXTRA_REFERER, page)
            .putExtra(PlayerActivity.EXTRA_UA, web.settings.userAgentString)
            .putExtra(PlayerActivity.EXTRA_COOKIE, CookieManager.getInstance().getCookie(mediaUrl) ?: "")
            .putStringArrayListExtra(PlayerActivity.EXTRA_HEADERS,
                ArrayList(synchronized(found) { foundHeaders[mediaUrl] }.orEmpty().map { "${it.key}\n${it.value}" })))
    }


    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() { web.destroy(); super.onDestroy() }

    inner class Bridge {
        @JavascriptInterface
        fun media(url: String) = consider(url, fromVideoTag = true)
        /** 페이지 번역용 글 조각 묶음: [[번호, 글], ...] */
        @JavascriptInterface
        fun translatePage(json: String) = translateBatch(json)
        /** 링크·페이지 글에서 찾은 주소: 영상 확장자일 때만 */
        @JavascriptInterface
        fun candidate(url: String) {
            val path = android.net.Uri.parse(url).path ?: return
            if (!Regex("""\.(m3u8|mpd|mp4|webm|m4v)$""", RegexOption.IGNORE_CASE).containsMatchIn(path)) return
            if (path.contains("/wiki/") || path.contains("index.php")) return
            consider(url)
        }
    }

    companion object {
        /** <video>/<source> 태그의 실제 주소(blob 제외)를 2초마다 앱에 알림 */
        /** 화면에 보이는 글 조각을 모아 앱에 보내고, 번역이 오면 바꿔 넣음 (원문은 보관해 되돌리기 가능) */
        private const val TRANSLATE_JS = """
            (function(){
              if (!window.__tr) {
                var nodes = [], orig = [];
                window.__tr = {
                  apply: function(i, t){ var n = nodes[i]; if (!n) return; if (orig[i] === undefined) orig[i] = n.nodeValue; n.nodeValue = t; },
                  restore: function(){ for (var i = 0; i < nodes.length; i++) if (orig[i] !== undefined) { nodes[i].nodeValue = orig[i]; } orig = []; nodes = []; },
                  start: function(){
                    var w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, {
                      acceptNode: function(n){
                        var p = n.parentNode; if (!p) return NodeFilter.FILTER_REJECT;
                        var tag = p.nodeName; if (/^(SCRIPT|STYLE|NOSCRIPT|TEXTAREA|CODE|PRE)$/.test(tag)) return NodeFilter.FILTER_REJECT;
                        var t = n.nodeValue.trim(); if (t.length < 2 || /^[\d\s\p{P}]+$/u.test(t)) return NodeFilter.FILTER_REJECT;
                        return NodeFilter.FILTER_ACCEPT;
                      }});
                    // 화면에 보이는 글부터 번역되도록: 화면 위치 기준으로 정렬
                    var list = [], n, vh = window.innerHeight;
                    while ((n = w.nextNode())) {
                      if (nodes.indexOf(n) >= 0) continue;
                      var r = n.parentNode.getBoundingClientRect();
                      if (r.width === 0 && r.height === 0) continue;          // 숨겨진 글은 제외
                      nodes.push(n);
                      var top = r.top < 0 ? 100000 + (-r.top) : (r.top > vh ? 50000 + r.top : r.top);
                      list.push([top, nodes.length - 1, n.nodeValue.trim()]);
                    }
                    list.sort(function(a, b){ return a[0] - b[0]; });
                    for (var k = 0; k < list.length; k += 30)
                      SubtitleBridge.translatePage(JSON.stringify(list.slice(k, k + 30).map(function(x){ return [x[1], x[2]]; })));
                  }
                };
              }
              window.__tr.start();
            })();
        """

        private const val SCAN_JS = """
            (function(){
              if (window.__subScan) return; window.__subScan = true;
              var seen = {};
              function abs(u){ try { return new URL(u, location.href).href; } catch(e) { return null; } }
              function send(u, tag){
                u = abs(u); if (!u || u.indexOf('http') !== 0 || seen[u]) return; seen[u] = 1;
                if (tag) SubtitleBridge.media(u); else SubtitleBridge.candidate(u);
              }
              var re = /https?:[^"'\s<>()]+?\.(?:m3u8|mpd|mp4|webm|m4v)(?:\?[^"'\s<>()]*)?/gi;
              function scan(){
                // 1) 재생 전이라도 <video>/<source>/<audio>에 적힌 주소
                document.querySelectorAll('video, video source, audio, audio source').forEach(function(v){
                  [v.currentSrc, v.src, v.getAttribute('src'), v.getAttribute('data-src')].forEach(function(s){
                    if (s && s.indexOf('blob:') !== 0) send(s, true);
                  });
                });
                // 2) 영상 파일로 바로 가는 링크
                document.querySelectorAll('a[href]').forEach(function(a){ send(a.getAttribute('href'), false); });
                // 3) 페이지 안(설정값·JSON 등)에 적힌 영상 주소
                var html = document.documentElement.innerHTML;
                if (html.length < 3000000) { var m; re.lastIndex = 0; while ((m = re.exec(html)) !== null) send(m[0].replace(/&amp;/g, '&'), false); }
              }
              scan(); setInterval(scan, 2000);
            })();
        """
    }
}
