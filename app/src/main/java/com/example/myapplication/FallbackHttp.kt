package com.example.myapplication

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.util.concurrent.atomic.AtomicInteger

/**
 * 영상 서버가 403/401로 거절하면 헤더 조합을 바꿔 다시 요청한다.
 * 기기·브라우저 버전에 따라 넘겨받은 헤더(Origin, sec-* 등) 때문에 거절되는 경우가 있어서,
 * [전체 헤더] → [Origin 제외] → [Referer만] → [헤더 없음] 순서로 시도한다.
 * 한 번 통한 조합은 기억해 두고 다음 요청부터 바로 쓴다 (플레이어·자막용 플레이어 공유).
 */
@UnstableApi
class FallbackHttp(userAgent: String?, headers: Map<String, String>) : DataSource.Factory {

    private val profiles: List<DefaultHttpDataSource.Factory>
    private val working = AtomicInteger(0)

    init {
        val referer = headers.filterKeys { it.equals("Referer", true) }
        val sets = listOf(
            headers,
            headers.filterKeys { !it.equals("Origin", true) },
            referer,
            emptyMap(),
        ).distinct()
        profiles = sets.map {
            DefaultHttpDataSource.Factory()
                .setUserAgent(userAgent)
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(it)
        }
    }

    override fun createDataSource(): DataSource = Source()

    private inner class Source : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var current: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
        }

        override fun open(dataSpec: DataSpec): Long {
            val start = working.get()
            var last: HttpDataSource.InvalidResponseCodeException? = null
            for (i in start until profiles.size) {
                val ds = profiles[i].createDataSource().also { d -> listeners.forEach { d.addTransferListener(it) } }
                try {
                    val len = ds.open(dataSpec)
                    current = ds
                    if (i != start) working.compareAndSet(start, i)
                    return len
                } catch (e: HttpDataSource.InvalidResponseCodeException) {
                    runCatching { ds.close() }
                    if (e.responseCode != 403 && e.responseCode != 401) throw e
                    last = e
                }
            }
            throw last!!
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            current!!.read(buffer, offset, length)

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            current?.responseHeaders ?: emptyMap()

        override fun close() {
            try { current?.close() } finally { current = null }
        }
    }
}
