package com.example.myapplication

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.google.android.gms.tasks.Tasks
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TreeMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * 미리 처리하는 자막 엔진.
 * 같은 영상을 소리 없이 2배속으로 앞서 재생하는 "선행 플레이어"에서 소리만 꺼내
 * 문장 단위로 Whisper 인식 → Hy-MT3 번역을 해 두고, 재생 시간별 자막(Cue)으로 저장한다.
 * 화면의 메인 플레이어는 이 자막을 재생 시간에 맞춰 보여주기만 하므로 지연이 없다.
 */
@OptIn(UnstableApi::class)
class LookaheadSubtitler(
    private val ctx: Context,
    private val mediaItem: MediaItem,
    private val dataSourceFactory: DataSource.Factory,
    private val mainPositionMs: () -> Long,
    private val onStatus: (String) -> Unit,
    /** 선행 플레이어가 끝내 영상을 못 가져올 때 (메인은 자막 없이 재생) */
    private val onFailed: (String) -> Unit = {}
) {
    private var retries = 0
    data class Cue(val startMs: Long, val endMs: Long, val text: String)

    private val cues = TreeMap<Long, Cue>()
    @Volatile var processedUntilMs = 0L; private set   // 여기까지는 자막 준비 완료
    @Volatile var readyUntilMs = 0L; private set       // 실제로 자막(번역)까지 끝난 위치
    @Volatile private var estProcMs = 5000L              // 한 문장 처리에 걸리는 평균 시간
    private var lastJumpAt = 0L
    @Volatile var ended = false; private set
    @Volatile var ready = false; private set            // 모델 로드 완료

    private class Pcm(val gen: Int, val timeMs: Long, val sr: Int, val data: FloatArray, val end: Boolean = false)

    private val queue = LinkedBlockingQueue<Pcm>()
    private val queuedMs = AtomicLong(0)
    private val capture = CaptureProcessor()
    @Volatile private var targetGen = 1
    @Volatile private var running = true
    private val main = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var pipelineThread: Thread? = null

    /** 재생 시간에 해당하는 자막 (없으면 null) */
    fun cueAt(posMs: Long): String? = if (live) liveCueNow() else synchronized(cues) {
        val e = cues.floorEntry(posMs) ?: return null
        val c = e.value
        val next = cues.higherKey(c.startMs)
        val until = minOf(c.endMs + 1500, next ?: Long.MAX_VALUE)
        if (posMs < until) c.text else null
    }

    fun start(startMs0: Long) {
        var startMs = startMs0
        // 같은 영상을 같은 설정으로 전에 봤으면 저장된 자막부터 사용
        loadCache()?.let { (until, complete) ->
            if (complete) {
                Log.i(TAG, "저장된 자막 사용 (전체)")
                processedUntilMs = Long.MAX_VALUE / 4; readyUntilMs = processedUntilMs
                ready = true; ended = true; fromCacheComplete = true
                onStatus("")
                return
            }
            if (until > startMs) { Log.i(TAG, "저장된 자막 사용 (~${until / 1000}s)"); startMs = until }
        }
        val rf = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(
                context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf<AudioProcessor>(capture))
                .build()
        }
        val p = ExoPlayer.Builder(ctx, rf)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
        p.volume = 0f                                                     // 소리 없이
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()       // 화면은 해독하지 않음
        p.playbackParameters = PlaybackParameters(2f)                     // 2배속으로 앞서 감
        p.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                val p0 = player ?: return
                if (!live && p0.isCurrentMediaItemLive) {
                    live = true
                    Log.i(TAG, "실시간 방송 → 몇 초 늦은 실시간 자막으로 전환")
                    onStatus("")
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) queue.offer(Pcm(targetGen, 0, 0, FloatArray(0), end = true))
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Log.e(TAG, "선행 플레이어 오류", error)
                // 사이트가 동시 접속을 잠깐 막는 경우가 있어 몇 초 뒤 두 번까지 다시 시도
                if (retries < 2 && running) {
                    retries++
                    main.postDelayed({
                        player?.let { it.seekTo(maxOf(seekStartMs, processedUntilMs)); it.prepare() }
                    }, 2500L * retries)
                } else onFailed(httpReason(error))
            }
        })
        seekStartMs = startMs
        capture.requestSeek(startMs)
        // 처음(0초)부터면 위치를 지정하지 않음 → 생방송이면 가장 최근 지점부터
        if (startMs > 0) p.setMediaItem(mediaItem, startMs) else p.setMediaItem(mediaItem)
        p.prepare()
        p.playWhenReady = false        // 모델 준비 후 시작
        player = p
        processedUntilMs = startMs; readyUntilMs = startMs
        contiguous = true; contigFrom = if (cacheLoadedUntil > 0) 0L else startMs

        pipelineThread = Thread { pipeline() }.also { it.start() }
        main.post(throttle)
    }

    /** 사용자가 준비된 범위 밖으로 이동하면 그 지점부터 다시 처리 */
    fun onUserSeek(posMs: Long) {
        if (live) return
        if (fromCacheComplete) return
        val covered = posMs >= seekStartMs && posMs <= processedUntilMs + 2000
        if (covered) return
        jumpTo(posMs)
    }

    private fun jumpTo(posMs: Long) {
        Log.i(TAG, "선행 처리 위치 이동 → ${posMs / 1000.0}s")
        seekStartMs = posMs
        targetGen = capture.flushGen + 1
        queue.clear(); queuedMs.set(0)
        val dropped = jobs.size; jobs.clear(); pendingJobs.addAndGet(-dropped)
        contiguous = false
        processedUntilMs = posMs
        readyUntilMs = posMs
        lastJumpAt = System.currentTimeMillis()
        ended = false
        capture.requestSeek(posMs)
        player?.seekTo(posMs)
        if (ready) player?.play()
    }
    @Volatile private var seekStartMs = 0L

    /** 선행 플레이어 속도 조절: 처리 대기 소리가 많거나 너무 앞서 가면 잠시 멈춤 */
    private val throttle = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!running) return
            if (live) {
                // 생방송: 앞서 갈 수 없으므로 같은 속도로 따라가며 바로바로 자막
                if (p.playbackParameters.speed != 1f) p.playbackParameters = PlaybackParameters(1f)
                if (ready && !p.isPlaying) p.play()
                main.postDelayed(this, 500); return
            }
            val backlog = queuedMs.get()
            val mainPos = mainPositionMs()
            val lead = processedUntilMs - mainPos
            // 자막 준비가 영상보다 뒤처지면(처리 속도 부족) 처리 시간만큼 앞으로 건너뛰어 다음 자막부터 맞춤.
            // 건너뛴 뒤에는 그 처리가 끝날 때까지 기다림(계속 건너뛰며 작업을 버리지 않도록)
            val sinceJump = System.currentTimeMillis() - lastJumpAt
            // 인식(소리 자르기+Whisper)까지 영상보다 뒤처졌을 때만 건너뜀.
            // 번역만 밀린 경우는 번역 스레드가 이미 지나간 문장을 건너뛰어 따라잡음
            if (ready && !ended && p.playbackState != Player.STATE_IDLE && processedUntilMs < mainPos - 1500 &&
                sinceJump > maxOf(estProcMs * 2, 8000L)) {
                jumpTo(mainPos + estProcMs + 2500)
            }
            val shouldRun = ready && !ended && backlog < 20_000 && lead < 180_000
            val shouldStop = backlog > 30_000 || lead > 240_000
            // 처리에 여유가 있으면 더 빨리 앞서 가고, 밀리면 2배속으로
            val speed = if (backlog < 6_000 && pendingJobs.get() <= 1 && lead < 120_000) 4f else 2f
            if (p.playbackParameters.speed != speed) p.playbackParameters = PlaybackParameters(speed)
            if (shouldStop && p.isPlaying) p.pause()
            else if (shouldRun && !p.isPlaying && p.playbackState != Player.STATE_ENDED) p.play()
            if (dirty && System.currentTimeMillis() - lastSave > 15_000) saveCache()
            main.postDelayed(this, 500)
        }
    }

    // ── 처리 파이프라인 ─────────────────────────────────────────────
    // 인식 스레드(소리 자르기 + Whisper)와 번역 스레드(Hy-MT3)를 따로 돌려,
    // 한 문장을 번역하는 동안 다음 문장을 미리 인식한다.
    private class Job(val gen: Int, val startMs: Long, val endMs: Long, val ja: String, val recogMs: Long)
    private val jobs = LinkedBlockingQueue<Job>()
    private val pendingJobs = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var handles: Engines.Handles? = null

    private fun pipeline() {
        val h = Engines.acquire(ctx, onStatus)
        if (h == null) { onStatus("Whisper 모델이 없습니다. 메인 화면에서 먼저 받아주세요."); return }
        handles = h
        val whisper = h.whisper
        val threads = Engines.whisperThreads()
        val glossary = Models.glossary(ctx)
        val lang = Models.lang(ctx)
        val hint = glossary.joinToString(if (lang == Models.Lang.JA) "、" else ", ") { it.first }
        ready = true
        onStatus("자막 준비 중…")
        translatorThread = Thread { translator(h.llm, glossary) }.also { it.start() }

        val vad = h.vad
        // 모든 처리는 16kHz로: 들어오는 소리를 바로 변환
        val rs = Resampler()
        val seg = FloatArray(16000 * 12); var segLen = 0; var segStartMs = 0L
        var speechF = 0; var silenceF = 0
        var gen = -1
        var fastStart = false        // 위치 이동 직후에만 켜짐 (처음 시작은 어차피 미리 준비하므로 평소처럼)
        // 말소리 판정 대기 중인 소리 + 앞부분 문맥(VAD는 호출마다 상태가 초기화되므로 앞 0.256초를 같이 넣음)
        var pend = FloatArray(16000 * 4); var pendLen = 0; var pendStartMs = 0L
        val ctxLen = 512 * 8
        val tail = FloatArray(ctxLen); var tailLen = 0

        fun cut(endMs: Long) {
            if (speechF >= 8 && segLen > 0) {
                val audio = seg.copyOf(segLen)
                val t0 = System.currentTimeMillis()
                val parts = splitSentences(
                    WhisperLib.transcribeSegments(whisper, audio, threads, lang.code, hint), segStartMs, endMs, glossary)
                val took = System.currentTimeMillis() - t0
                if (parts.isNotEmpty()) {
                    parts.forEachIndexed { k, p ->
                        pendingJobs.incrementAndGet()
                        jobs.offer(Job(gen, p.first, p.second, p.third, if (k == 0) took else 0))
                    }
                } else if (pendingJobs.get() == 0) readyUntilMs = maxOf(readyUntilMs, endMs)
            } else if (pendingJobs.get() == 0) readyUntilMs = maxOf(readyUntilMs, endMs)
            segLen = 0; speechF = 0; silenceF = 0
        }

        /** 512샘플(32ms) 한 덩어리를 문장 자르기 규칙에 반영 */
        fun frame(src: FloatArray, off: Int, tMs: Long, speech: Boolean) {
            if (segLen == 0) segStartMs = tMs
            if (segLen + 512 > seg.size) cut(tMs)
            if (segLen == 0) segStartMs = tMs
            System.arraycopy(src, off, seg, segLen, 512); segLen += 512
            if (speech) { speechF++; silenceF = 0 } else silenceF++
            val segSec = segLen / 16000f
            if (speechF == 0 && segSec > 0.3f) {
                // 말이 없으면 앞 0.3초만 남기고 버림
                val keep = 4800
                System.arraycopy(seg, segLen - keep, seg, 0, keep); segLen = keep
                segStartMs = tMs + 32 - 300
            } else if (fastStart && ((silenceF >= 10 && segSec >= 1.2f) || segSec >= 4f)) {
                // 시작·위치 이동 직후 첫 문장은 짧게 잘라 바로 처리 (자막이 빨리 나오게)
                fastStart = false
                cut(tMs + 32)
            } else if ((silenceF >= 16 && segSec >= 3f) || (silenceF >= 25 && segSec >= 1f) || segSec >= 10f) {
                // 너무 짧게 자르면 Whisper가 앞뒤 문맥 없이 틀리게 듣기 쉬움 → 3초 이상 모아서 인식하고,
                // 자막은 인식 결과를 문장별로 나눠 각자 제 시간에 띄움
                cut(tMs + 32)
            }
            processedUntilMs = maxOf(processedUntilMs, tMs + 32 - segLen * 1000L / 16000)
            if (speechF == 0 && pendingJobs.get() == 0) readyUntilMs = maxOf(readyUntilMs, processedUntilMs)
        }

        /** 쌓인 소리를 32ms 단위로 말소리 판정 후 처리 */
        fun drain(force: Boolean) {
            val nF = pendLen / 512
            if (nF == 0 || (!force && nF < 10)) return
            val probs: FloatArray? = if (vad != 0L) {
                val input = FloatArray(tailLen + nF * 512)
                System.arraycopy(tail, 0, input, 0, tailLen)
                System.arraycopy(pend, 0, input, tailLen, nF * 512)
                val p = WhisperLib.vadProbs(vad, input)
                val skip = tailLen / 512
                if (p.size >= skip + nF) p.copyOfRange(skip, skip + nF) else null
            } else null
            for (f in 0 until nF) {
                val off = f * 512
                val speech = if (probs != null) probs[f] > 0.5f else {
                    var sum = 0f
                    for (k in off until off + 512) { val v = pend[k]; sum += v * v }
                    sqrt(sum / 512) > 0.01f        // VAD 모델이 없으면 소리 크기로
                }
                frame(pend, off, pendStartMs + f * 32L, speech)
            }
            // 판정한 끝부분을 다음 VAD 문맥으로 보관
            val used = nF * 512
            val keep = minOf(ctxLen, used)
            System.arraycopy(pend, used - keep, tail, 0, keep); tailLen = keep
            System.arraycopy(pend, used, pend, 0, pendLen - used); pendLen -= used
            pendStartMs += nF * 32L
        }

        while (running) {
            val c = queue.take()
            if (!running) break
            if (c.gen != targetGen) { queuedMs.addAndGet(-durMs(c)); continue }  // 이동 전 소리는 버림
            if (c.gen != gen) {
                fastStart = gen != -1
                gen = c.gen; segLen = 0; speechF = 0; silenceF = 0
                pendLen = 0; tailLen = 0; rs.reset()
            }
            if (c.end) {
                drain(true)
                cut(processedUntilMs)
                ended = true
                onStatus("")
                continue
            }
            queuedMs.addAndGet(-durMs(c))
            val s16 = rs.process(c.data, c.sr)
            if (pendLen == 0) pendStartMs = c.timeMs
            if (pendLen + s16.size > pend.size) pend = pend.copyOf(maxOf(pend.size * 2, pendLen + s16.size))
            System.arraycopy(s16, 0, pend, pendLen, s16.size); pendLen += s16.size
            drain(false)
        }
        jobs.offer(Job(-1, 0, 0, "", 0))           // 번역 스레드 종료 신호
        translatorThread?.join(30_000)
        handles = null
        Engines.release()
    }

    private var translatorThread: Thread? = null
    @Volatile private var llmEstMs = 4000L      // Hy-MT3 한 문장 번역 평균 시간

    private fun translator(llm: Long, glossary: List<Pair<String, String>>) {
        val lang = Models.lang(ctx)
        val style = Models.style(ctx)
        var prevJa = ""; var prevKo = ""; var prevGen = -1
        val names = LinkedHashMap<String, String>()          // 이 영상에서 배운 이름 → 한국어 표기
        val tried = HashSet<String>()
        // 영어 고유명사(문장 중간의 대문자 단어)만. 일본어 가타카나는 외래어·이름이 섞여 따로 번역하면 틀리기 쉬워 제외
        val nameRe: Regex? = if (lang == Models.Lang.EN) Regex("(?<=[a-z,;] )[A-Z][a-z]+(?: [A-Z][a-z]+)*") else null
        while (true) {
            val j = jobs.take()
            if (j.gen < 0 || !running) break
            if (j.gen != prevGen) { prevGen = j.gen; prevJa = ""; prevKo = "" }   // 위치 이동 후엔 앞 문맥 없음
            // 번역이 밀려 이미 화면에서 지나간 문장은 건너뜀 (다음 문장부터 제때 나오게)
            val mainNow = mainPositionMs()
            if (!live && j.endMs < mainNow - 500) {
                pendingJobs.decrementAndGet()
                readyUntilMs = maxOf(readyUntilMs, j.endMs)
                firstSkipMs = minOf(firstSkipMs, j.startMs)   // 저장할 때 여기부터는 다시 만들도록
                Log.i(TAG, "번역 건너뜀(이미 지나감) ${j.startMs / 1000.0}s: ${j.ja}")
                prevJa = j.ja; prevKo = ""
                continue
            }
            val t0 = System.currentTimeMillis()
            val ja = j.ja
            var ko = ""
            // Hy-MT3로 번역하면 화면에 나올 때까지 못 끝낼 것 같으면, 빠른 ML Kit로 대신 (건너뛰는 것보다 나음)
            // 재생 시작 전(0초)엔 항상 Hy-MT3. 생방송은 번역 대기 문장이 쌓이지 않았을 때만 Hy-MT3
            val inTime = if (live) pendingJobs.get() <= 1 else (mainNow < 500 || j.startMs - mainNow > llmEstMs)
            // 새 이름은 (시간 여유가 있을 때) 한 번만 따로 번역해 두고, 이후 문장에서는 그 표기를 쓰도록 알려줌
            if (nameRe != null && llm != 0L && inTime && !live && names.size < 60 && (mainNow < 500 || j.startMs - mainNow > llmEstMs * 2)) {
                nameRe.findAll(ja).map { it.value }.firstOrNull { n -> n !in tried && glossary.none { it.first == n } }?.let { n ->
                    tried += n
                    val k = runCatching { HymtPrompt.translate(llm, n, emptyList(), emptyList(), Models.Style.AUTO) }.getOrDefault("")
                        .trim().trimEnd('.', '。', '!', '?')
                    val ok = k.isNotEmpty() && k.length <= 15 && k.none { it in '぀'..'ヿ' || it in 'a'..'z' || it in 'A'..'Z' }
                    if (ok) { names[n] = k; Log.i(TAG, "이름 기억: $n → $k") }
                }
            }
            val terms = glossary + names.filter { (n, _) -> glossary.none { it.first == n } }.map { it.key to it.value }
            if (llm != 0L && inTime) ko = runCatching {
                HymtPrompt.translate(llm, ja, if (prevJa.isEmpty()) emptyList() else listOf(prevJa), terms, style)
            }.getOrDefault("")
            // 앞 문장 번역을 다시 섞어 내놓으면 맥락 없이 다시 번역
            val prevWords = prevKo.split(' ', ',', '.', '?', '!').filter { it.length >= 2 }.toSet()
            val echoed = prevWords.count { ko.contains(it) }
            if (llm != 0L && inTime && prevKo.length >= 6 && (ko.contains(prevKo.take(6)) || echoed >= 3)) ko = runCatching {
                HymtPrompt.translate(llm, ja, emptyList(), terms, style)
            }.getOrDefault(ko)
            // 번역이 비었거나 원문 글자가 많이 남아 있으면(번역 실패) ML Kit로 대신
            val untranslated = if (lang == Models.Lang.JA) ko.count { it in '぀'..'ヿ' } > ko.length / 4
                               else ko.count { it in 'a'..'z' || it in 'A'..'Z' } > ko.length / 2
            if (ko.isEmpty() || untranslated)
                ko = runCatching { Tasks.await(Models.translatorFor(lang).translate(ja)) }.getOrDefault("")
            // 위치를 옮겼더라도 시간은 정확하므로 버리지 않고 저장
            if (ko.isNotEmpty()) synchronized(cues) { cues[j.startMs] = Cue(j.startMs, j.endMs, ko) }
            if (ko.isNotEmpty() && live) {     // 생방송: 번역되는 즉시 화면에 (말 길이만큼, 최소 3초)
                liveCue = ko; liveCueAt = System.currentTimeMillis(); liveDur = maxOf(3000L, j.endMs - j.startMs + 1500)
            }
            prevJa = ja; prevKo = ko
            val took = System.currentTimeMillis() - t0
            if (llm != 0L && inTime) llmEstMs = (llmEstMs * 2 + took) / 3
            estProcMs = (estProcMs * 2 + j.recogMs + took) / 3
            pendingJobs.decrementAndGet()
            readyUntilMs = maxOf(readyUntilMs, j.endMs)
            dirty = true
            Log.i(TAG, "자막 ${j.startMs / 1000.0}s~${j.endMs / 1000.0}s (인식 ${j.recogMs}ms, 번역 ${took}ms): $ja → $ko")
        }
    }

    /**
     * Whisper가 잘게 나눈 조각(약 20글자, 각자 시간 있음)을 문장 끝(。！？.!?)에서 끊고,
     * 문장 끝이 없이 길게 이어지면 약 4초·30글자 단위로 나눠 자막으로 묶음. 결과: (시작ms, 끝ms, 문장)
     */
    private fun splitSentences(segs: List<WhisperLib.Seg>, baseMs: Long, endMs: Long,
                               glossary: List<Pair<String, String>>): List<Triple<Long, Long, String>> {
        val en = Models.lang(ctx) == Models.Lang.EN
        val jaRe = Regex("[^。！？!?]+[。！？!?]*")
        val enSplit = Regex("(?<=[.!?])\\s+")     // 영어: 마침표 뒤 띄어쓰기에서만 (3.5 같은 숫자는 안 나눔)
        // 1) 조각 안의 문장 끝에서 나누고 글자 수 비율로 시간 배분
        val pieces = ArrayList<Triple<Long, Long, String>>()
        for (sg in segs) {
            val text = clean(sg.text, glossary)
            if (text.isEmpty()) continue
            val s0 = baseMs + sg.t0
            val s1 = minOf(endMs, baseMs + maxOf(sg.t1, sg.t0 + 200))
            val parts = (if (en) text.split(enSplit).asSequence() else jaRe.findAll(text).map { it.value })
                .map { it.trim() }.filter { it.isNotEmpty() }.toList()
            val total = parts.sumOf { it.length }.coerceAtLeast(1)
            var acc = 0
            for (p in parts) {
                val a = s0 + (s1 - s0) * acc / total
                acc += p.length
                pieces += Triple(a, s0 + (s1 - s0) * acc / total, p)
            }
        }
        // 2) 문장이 끝날 때까지 이어 붙임. 너무 길면(7초 또는 일본어 45자/영어 140자) 나누고,
        //    3.5초가 넘은 상태에서 쉼표(、,)가 나오면 거기서 자연스럽게 나눔 (문장 중간을 마구 자르면 번역이 어색해짐)
        val maxChars = if (en) 140 else 45
        val out = ArrayList<Triple<Long, Long, String>>()
        var gStart = 0L; var gEnd = 0L; val sb = StringBuilder()
        fun flush() { if (sb.isNotBlank()) out += Triple(gStart, gEnd, sb.toString().trim()); sb.setLength(0) }
        for ((a, b, t) in pieces) {
            if (sb.isNotEmpty() && (b - gStart > 7000 || sb.length + t.length > maxChars)) flush()
            if (sb.isEmpty()) gStart = a
            if (sb.isNotEmpty() && en) sb.append(' ')
            sb.append(t); gEnd = b
            val ended = if (en) t.endsWith('.') || t.endsWith('!') || t.endsWith('?')
                        else t.last() in "。！？!?"
            if (ended && sb.length >= 4) flush()
            else if ((t.endsWith(',') || t.endsWith('、')) && gEnd - gStart > 3500) flush()
        }
        flush()
        // 3) 아주 짧은 자막(4글자 미만)은 앞 자막에 붙임
        val merged = ArrayList<Triple<Long, Long, String>>()
        for (c in out) {
            val last = merged.lastOrNull()
            if (last != null && c.third.length < 4 && c.first - last.second < 1000)
                merged[merged.size - 1] = Triple(last.first, c.second, last.third + (if (en) " " else "") + c.third)
            else merged += c
        }
        return merged
    }

    /** 여러 덩어리로 들어오는 소리를 끊김 없이 16kHz로 변환 (선형 보간, 덩어리 경계 이어붙임) */
    private class Resampler {
        private var pos = 0.0          // 다음 출력 샘플의 입력 위치 (이전 덩어리 마지막 샘플 = -1)
        private var last = 0f
        private var has = false
        fun reset() { pos = 0.0; has = false }
        fun process(src: FloatArray, sr: Int): FloatArray {
            if (sr == 16000) return src
            val step = sr / 16000.0
            if (src.isEmpty()) return src
            if (!has) { pos = 0.0; has = true; last = src[0] }
            val n = if (pos < src.size - 1) Math.ceil((src.size - 1 - pos) / step).toInt() else 0
            val out = FloatArray(n)
            for (j in 0 until n) {
                val x = pos + j * step
                val i0 = Math.floor(x).toInt()
                val f = (x - i0).toFloat()
                val a = if (i0 < 0) last else src[i0]
                out[j] = a * (1 - f) + src[i0 + 1] * f
            }
            pos += n * step
            last = src[src.size - 1]
            pos -= src.size        // 다음 덩어리 기준 위치로 (마지막 샘플 = -1)
            return out
        }
    }

    private fun durMs(c: Pcm) = if (c.sr == 0) 0L else c.data.size * 1000L / c.sr

    /** 원본 샘플레이트 → Whisper용 16kHz (선형 보간) */
    private fun resample(src: FloatArray, len: Int, sr: Int): FloatArray {
        if (sr == 16000) return src.copyOf(len)
        val outLen = (len.toLong() * 16000 / sr).toInt()
        val out = FloatArray(outLen)
        val step = sr / 16000.0
        for (j in 0 until outLen) {
            val x = j * step
            val i0 = x.toInt().coerceAtMost(len - 1)
            val i1 = (i0 + 1).coerceAtMost(len - 1)
            val f = (x - i0).toFloat()
            out[j] = src[i0] * (1 - f) + src[i1] * f
        }
        return out
    }

    private fun clean(raw: String, glossary: List<Pair<String, String>>): String {
        var s = raw.replace(Regex("[\\(（\\[【♪].*?[\\)）\\]】♪]"), "").trim()
        s = s.replace(Regex("(.{1,8}?)\\1{2,}"), "$1")
        // 같은 문장을 두 번 이상 연달아 들은 경우 한 번만 (예: "この世界は… この世界は…")
        s = s.replace(Regex("(.{4,40}?)[\\s、。,]*(\\1[\\s、。,]*)+"), "$1").trim()
        if (glossary.isNotEmpty()) {
            var rest = s
            glossary.forEach { rest = rest.replace(it.first, "") }
            if (rest.all { !it.isLetterOrDigit() }) return ""
        }
        if (listOf("ご視聴ありがとうございました", "チャンネル登録", "お疲れ様でした",
                "Thank you for watching", "Thanks for watching", "Please subscribe", "Subtitles by").any { s.contains(it, true) }) return ""
        if (s.all { !it.isLetterOrDigit() }) return ""
        return s
    }

    fun release() {
        if (!fromCacheComplete) saveCache()
        failed = true
        running = false
        main.removeCallbacks(throttle)
        queue.offer(Pcm(-1, 0, 0, FloatArray(0), end = true))
        player?.release(); player = null
        // 모델 해제는 파이프라인 스레드가 끝나면서 처리
    }

    // ── 선행 플레이어의 소리를 가로채는 오디오 처리기 ──────────────────────
    private inner class CaptureProcessor : BaseAudioProcessor() {
        @Volatile var flushGen = 0
        @Volatile private var pendingSeekMs = -1L
        private var baseMs = 0L
        private var frames = 0L

        fun requestSeek(ms: Long) { pendingSeekMs = ms }

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT)
                throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
            return inputAudioFormat     // 소리는 그대로 통과
        }

        override fun onFlush() = applyPendingSeek()

        /** 위치 이동 요청이 있으면 시간 기준을 새 위치로 맞춤 */
        private fun applyPendingSeek() {
            val s = pendingSeekMs
            if (s >= 0) { baseMs = s; frames = 0; pendingSeekMs = -1; flushGen++ }
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val remaining = inputBuffer.remaining()
            if (remaining == 0) return
            if (flushGen == 0) applyPendingSeek()   // 첫 소리 전에 flush가 안 왔을 때 대비
            val ch = inputAudioFormat.channelCount
            val sr = inputAudioFormat.sampleRate
            val n = remaining / (2 * ch)
            val shorts = inputBuffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
            val mono = FloatArray(n)
            for (i in 0 until n) {
                var s = 0f
                for (k in 0 until ch) s += shorts.get()
                mono[i] = s / ch / 32768f
            }
            val t = baseMs + frames * 1000L / sr
            frames += n
            queue.offer(Pcm(flushGen, t, sr, mono))
            queuedMs.addAndGet(n * 1000L / sr)

            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
        }
    }

    @Volatile private var failed = false

    // ── 만든 자막 저장 (영상 주소 + 설정별) ────────────────────────────────
    @Volatile private var dirty = false
    private var lastSave = 0L
    @Volatile private var contiguous = true     // 처음부터 빈틈 없이 처리 중인지
    private var contigFrom = 0L
    private var cacheLoadedUntil = 0L
    private var fromCacheComplete = false
    @Volatile private var firstSkipMs = Long.MAX_VALUE

    private fun cacheFile(): java.io.File {
        val u = android.net.Uri.parse(mediaItem.localConfiguration?.uri?.toString() ?: "")
        val key = "seg11|${Models.lang(ctx)}|${u.host}${u.path}|${Models.whisperFile(ctx).name}|${Models.engine(ctx)}|${Models.style(ctx)}|${Models.glossaryText(ctx).hashCode()}"
        val dir = java.io.File(ctx.filesDir, "cues").apply { mkdirs() }
        return java.io.File(dir, Integer.toHexString(key.hashCode()) + "_" + key.length + ".json")
    }

    /** (빈틈 없이 준비된 끝 위치, 영상 끝까지 완료 여부) */
    private fun loadCache(): Pair<Long, Boolean>? {
        val f = cacheFile(); if (!f.exists()) return null
        return runCatching {
        val o = org.json.JSONObject(f.readText())
        val arr = o.getJSONArray("cues")
        synchronized(cues) {
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                cues[c.getLong("s")] = Cue(c.getLong("s"), c.getLong("e"), c.getString("t"))
            }
        }
        cacheLoadedUntil = o.optLong("until", 0)
        cacheLoadedUntil to o.optBoolean("complete", false)
        }.getOrNull()
    }

    // ── 생방송 ──
    @Volatile var live = false; private set
    @Volatile private var liveCue: String? = null
    @Volatile private var liveCueAt = 0L
    @Volatile private var liveDur = 0L
    private fun liveCueNow(): String? = liveCue?.takeIf { System.currentTimeMillis() - liveCueAt < liveDur }

    @Synchronized private fun saveCache() {
        if (live) return
        lastSave = System.currentTimeMillis(); dirty = false
        runCatching {
            val arr = org.json.JSONArray()
            synchronized(cues) {
                cues.values.forEach { arr.put(org.json.JSONObject().put("s", it.startMs).put("e", it.endMs).put("t", it.text)) }
            }
            if (arr.length() == 0) return
            // 처음(0초)부터 빈틈 없이 처리한 구간만 "준비 완료"로 기록
            val until = if (contiguous && contigFrom == 0L) minOf(readyUntilMs, firstSkipMs) else cacheLoadedUntil
            val complete = contiguous && contigFrom == 0L && ended && pendingJobs.get() == 0 && firstSkipMs == Long.MAX_VALUE
            val o = org.json.JSONObject().put("until", until).put("complete", complete).put("cues", arr)
            val f = cacheFile(); val tmp = java.io.File(f.path + ".tmp")
            tmp.writeText(o.toString()); tmp.renameTo(f)
        }
    }

    companion object {
        const val TAG = "Lookahead"
        /** 오류를 사람이 읽을 수 있게: HTTP 응답 코드가 있으면 함께 */
        fun httpReason(e: Throwable): String {
            var c: Throwable? = e
            while (c != null) {
                if (c is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                    val host = c.dataSpec.uri.host ?: ""
                    val server = c.headerFields.entries.firstOrNull { it.key.equals("Server", true) }?.value?.firstOrNull()
                    return "HTTP ${c.responseCode} ($host${server?.let { ", $it" } ?: ""})"
                }
                c = c.cause
            }
            return (e as? androidx.media3.common.PlaybackException)?.errorCodeName ?: (e.message ?: "알 수 없는 오류")
        }
    }
}
