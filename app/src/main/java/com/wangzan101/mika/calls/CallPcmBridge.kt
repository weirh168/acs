package com.wangzan101.mika.calls

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Pipes carry 16 kHz input and 24 kHz output, PCM16 LE mono. Nothing is written to storage. */
internal class CallPcmBridge(
    private val capture: InputStream,
    private val playback: OutputStream,
    private val interruptPlayback: suspend () -> Boolean,
) {
    suspend fun run(
        session: CallRealtimeSession,
        greeting: String,
        counters: CallMediaCounters?,
        onTranscript: (String, String) -> Unit,
        onFinalTranscript: (String, String) -> Unit = { _, _ -> },
        awaitFarewellDrain: suspend (CallFarewellFence) -> Boolean = { false },
        commitFarewell: () -> Boolean = { false },
    ): Unit = coroutineScope {
        val playbackQueue = CallPlaybackQueue()
        val writerLock = Mutex()
        val assistantText = StringBuilder()
        val farewell = CallFarewellPlayback()
        val finished = CompletableDeferred<Unit>()
        var farewellWaiter: Job? = null
        fun cancelFarewellWaiter() { farewellWaiter?.cancel(); farewellWaiter = null }
        fun checkFarewell() {
            val fence = farewell.takeFence() ?: return
            farewellWaiter = launch {
                if (awaitFarewellDrain(fence) && commitDrainedFarewell(commitFarewell)) finished.complete(Unit)
            }
        }

        fun flushAssistantText(completed: Boolean = false) {
            if (assistantText.isNotBlank()) {
                val text = assistantText.toString()
                onTranscript("assistant", text)
                if (completed) onFinalTranscript("assistant", text)
            }
            assistantText.clear()
        }
        // The separate writer leaves model event collection responsive when a pipe is full.
        val holdInput = java.util.concurrent.atomic.AtomicBoolean(false)
        val echoGuard = CallEchoGuard()
        // 最后一次真的往通话里写音频的时刻:VOICE_CALL 采的是混音轨,自己刚说完的回声尾巴不能当成对方说话。
        val lastPlaybackNanos = java.util.concurrent.atomic.AtomicLong(0L)
        val holdSince = java.util.concurrent.atomic.AtomicLong(0L)
        // 对方的声音在 AI 说话时先不送上去:既免回声,也免一句插话就把播报掐掉。说完立刻恢复。
        fun holdCallerInput() {
            if (holdInput.getAndSet(true)) return
            holdSince.set(System.nanoTime())
            // 不再往云端发 mute:上行本来就是本地丢帧,云端静音消息在 1.25 里每帧都发一次,
            // 火山会话被这种高频控制消息打断,表现就是「接通后没声音」。
        }
        // 释放必须幂等:任何一条结束路径(AI 说完、被取消、写线程退出、超时兜底)都会调它。
        fun releaseCallerInput() {
            if (holdInput.getAndSet(false)) {
                val held = System.nanoTime() - holdSince.get()
                if (held > 0) counters?.holdEnded(held)
                holdSince.set(0L)
            }
        }
        val output = launch(Dispatchers.IO) {
            val pcm = ByteArray(CallPlaybackQueue.WRITE_BYTES)
            while (true) {
                val block = playbackQueue.take(pcm) ?: break
                try {
                    writerLock.withLock {
                        if (playbackQueue.isCurrent(block)) {
                            callPipeIo { playback.write(pcm, 0, block.byteCount) }
                            counters?.outputWritten(block.byteCount)
                            // 留一份刚播出去的声音做参考,用来认出采回来的自己的回声
                            echoGuard.remember(pcm, block.byteCount)
                        }
                    }
                } finally {
                    lastPlaybackNanos.set(System.nanoTime())
                    playbackQueue.release(block)
                }
            }
        }
        try {
            if (!session.setMuted(false) || (greeting.isNotBlank() && !session.sendGreeting(greeting))) {
                throw CallMediaFailure(tr(R.string.calls_more_bridge_greeting_rejected))
            }
            val input = launch(Dispatchers.IO) {
                val frame = ByteArray(session.inputChunkBytes)
                var position = 0
                while (true) {
                    val count = callPipeIo { capture.read(frame, position, frame.size - position) }
                    if (count < 0) throw CallMediaFailure(tr(R.string.calls_more_bridge_carrier_input_closed))
                    if (count == 0) continue
                    position += count
                    if (position == frame.size) {
                        counters?.inputRead()
                        // 兜底:AI 那头迟迟不发"说完了"(被取消、断线、丢帧)时,不能把上行一直掐着。
                        if (holdInput.get() && System.nanoTime() - holdSince.get() > HOLD_CALLER_INPUT_MAX_NS) {
                            releaseCallerInput()
                        }
                        // 只在两种时候挡:AI 正在说(收到了 audio.started 还没收到 done),或刚播完的尾巴里。
                        // 不用「播放队列空不空」当门:队列在长回复里几乎一直非空,会把对方的话一起挡掉。
                        val echoTail = System.nanoTime() - lastPlaybackNanos.get() < ECHO_TAIL_NS
                        // 三个理由挡这一帧:①AI 正在说(audio.started 到 done)②刚播完的 350ms 尾巴
                        // ③波形上几乎就是我们刚播出去的声音。
                        // 注意:挡的时候不能再调 holdCallerInput(),否则 holdInput 自己把自己锁住,
                        // 整通电话都放不开(1.23 就是这个死锁:1274 帧里只上去 7 帧)。
                        val looksLikeOwnVoice = echoGuard.isEcho(frame)
                        // 只要还有待播/在播的音频就挡(voice call 采集里全是我们自己的声音),
                        // 加上播完的尾巴和波形判断。这里不再动 holdInput,所以不会像 1.20 那样把自己锁死。
                        val playing = !playbackQueue.drained()
                        val drop = holdInput.get() || playing || echoTail || looksLikeOwnVoice
                        if (!drop) {
                            releaseCallerInput()
                            if (!session.sendPcm16(frame)) throw CallMediaFailure(tr(R.string.calls_more_bridge_volc_input_stopped))
                            counters?.inputAccepted(frame, System.nanoTime())
                        } else {
                            if (looksLikeOwnVoice) counters?.inputSkippedEcho() else counters?.inputSkippedWhileHeld()
                        }
                        position = 0
                    }
                }
            }
            val eventReader = launch {
                try {
                    session.events.collect { event ->
                        counters?.eventReceived(event)
                        when (event) {
                            is VolcRealtimeEvent.Audio -> {
                                val queuedBytes = playbackQueue.offer(event.pcm)
                                if (queuedBytes == null) {
                                    counters?.outputRejected()
                                    throw CallMediaFailure(tr(R.string.calls_more_bridge_pending_backlog))
                                }
                                cancelFarewellWaiter()
                                farewell.audio(event.pcm.size)
                                counters?.outputQueued(queuedBytes)
                            }
                            VolcRealtimeEvent.AssistantInterrupted -> {
                                cancelFarewellWaiter()
                                farewell.cancelCandidate()
                                if (farewell.hasPlaybackSinceFlush) {
                                    playbackQueue.invalidate()
                                    // First release any writer blocked on a full pipe. Flush again under
                                    // the writer lock to remove the last chunk that raced the first flush.
                                    val cleared = interruptPlayback() && withTimeoutOrNull(750) {
                                        writerLock.withLock { interruptPlayback() }
                                    } == true
                                    if (!cleared) throw CallMediaFailure(tr(R.string.calls_more_bridge_cannot_stop))
                                    farewell.afterPairedFlush()
                                }
                                // 播放已经冲掉,上行也必须放开:否则这一通电话之后 AI 永远听不到对方。
                                releaseCallerInput()
                                // Some providers report a second cancellation after user speech starts.
                                // Without newly accepted PCM, another flush would only reset the route.
                                flushAssistantText()
                            }
                            VolcRealtimeEvent.UserSpeaking -> {
                                // 对方开口不清空 AI 正在说的话,避免"对方一说话 AI 就哑了"
                                cancelFarewellWaiter()
                                farewell.cancelCandidate()
                            }
                            is VolcRealtimeEvent.UserTranscript -> {
                                cancelFarewellWaiter()
                                if (event.isFinal) {
                                    farewell.callerFinal(event.text, event.isCompleteFinal)
                                    onTranscript("caller", event.text)
                                    onFinalTranscript("caller", event.text)
                                } else farewell.cancelCandidate()
                            }
                            VolcRealtimeEvent.AssistantAudioStarted -> {
                                cancelFarewellWaiter()
                                farewell.audioStarted()
                                holdCallerInput()
                            }
                            VolcRealtimeEvent.AssistantAudioEnded -> {
                                farewell.audioEnded()
                                releaseCallerInput()
                                checkFarewell()
                            }
                            is VolcRealtimeEvent.AssistantTranscript -> {
                                val room = CallHistory.MAX_LINE_LENGTH - assistantText.length
                                if (room > 0) assistantText.append(event.delta.take(room))
                            }
                            VolcRealtimeEvent.AssistantTextEnded -> {
                                farewell.assistantFinal(assistantText.toString())
                                flushAssistantText(completed = true)
                                checkFarewell()
                            }
                            is VolcRealtimeEvent.Failed -> throw event.error
                            VolcRealtimeEvent.Closed -> throw CallMediaFailure(tr(R.string.calls_more_bridge_volc_session_closed))
                            else -> Unit
                        }
                    }
                    throw CallMediaFailure(tr(R.string.calls_more_bridge_volc_disconnected))
                } finally {
                    input.cancel()
                    flushAssistantText()
                }
            }
            try {
                // Keep the event reader active until the waiter actually issues the hangup.
                finished.await()
                eventReader.cancelAndJoin()
            } finally {
                cancelFarewellWaiter()
                eventReader.cancel()
            }
        } finally {
            // Closing both FDs is what releases a blocking read or write in a cancelled child.
            playbackQueue.close()
            output.cancel()
            runCatching { capture.close() }
            runCatching { playback.close() }
        }
    }
}

/** No suspension between checking for cancellation and committing on the call dispatcher. */
internal suspend fun commitDrainedFarewell(commit: () -> Boolean): Boolean {
    currentCoroutineContext().ensureActive()
    return commit()
}

/** 播完之后这段内的采集当回声丢掉(混音轨会把 AI 自己的声音也采回来)。 */
private const val ECHO_TAIL_NS = 350_000_000L

/** AI 说话期间最多把上行掐这么久;超过就是它没发"说完了",当没在说话处理。 */
private const val HOLD_CALLER_INPUT_MAX_MS = 6_000L
private const val HOLD_CALLER_INPUT_MAX_NS = HOLD_CALLER_INPUT_MAX_MS * 1_000_000L

/** Bounded by time at 24 kHz PCM16 mono, independent of cloud packet boundaries. */
internal class CallPlaybackQueue(capacityBytes: Int = MAX_PENDING_BYTES) {
    data class Block(val generation: Int, val byteCount: Int)

    private val lock = Any()
    private val pcm = ByteArray(capacityBytes)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var head = 0
    private var pending = 0
    private var writing = 0
    @Volatile private var generation = 0
    private var closed = false

    init { require(capacityBytes > 0 && capacityBytes % 2 == 0) }

    /** Returns occupied bytes, including the in-flight block; null means the packet did not fit. */
    fun offer(bytes: ByteArray): Int? = synchronized(lock) {
        if (closed || bytes.size % 2 != 0 || bytes.size > pcm.size - pending - writing) return null
        if (bytes.isEmpty()) return pending + writing
        val tail = (head + pending) % pcm.size
        val first = minOf(pcm.size - tail, bytes.size)
        bytes.copyInto(pcm, tail, 0, first)
        if (first < bytes.size) bytes.copyInto(pcm, 0, first)
        pending += bytes.size
        signal.trySend(Unit)
        pending + writing
    }

    /** One writer, at most one 20 ms block outside the ring. */
    suspend fun take(into: ByteArray): Block? {
        require(into.isNotEmpty() && into.size % 2 == 0)
        while (true) {
            synchronized(lock) {
                if (closed) return null
                check(writing == 0)
                if (pending > 0) {
                    val count = minOf(pending, into.size, WRITE_BYTES)
                    val first = minOf(pcm.size - head, count)
                    pcm.copyInto(into, 0, head, head + first)
                    if (first < count) pcm.copyInto(into, first, 0, count - first)
                    head = (head + count) % pcm.size
                    pending -= count
                    writing = count
                    return Block(generation, count)
                }
            }
            if (signal.receiveCatching().isClosed) return null
        }
    }

    /** 没有待播、也没有正在写的块:声音已经放完。 */
    fun drained(): Boolean = synchronized(lock) { pending == 0 && writing == 0 }

    fun isCurrent(block: Block): Boolean = generation == block.generation

    fun release(block: Block) = synchronized(lock) {
        if (isCurrent(block)) writing = 0
    }

    fun invalidate() = synchronized(lock) {
        generation++
        head = 0
        pending = 0
        writing = 0
    }

    fun close() = synchronized(lock) {
        closed = true
        invalidate()
        signal.close()
        Unit
    }

    companion object {
        private const val BYTES_PER_SECOND = VolcRealtimeClient.OUTPUT_SAMPLE_RATE * 2
        const val WRITE_BYTES = BYTES_PER_SECOND / 50
        // Covers short responses delivered faster than playback without an unbounded audio delay.
        const val MAX_PENDING_BYTES = BYTES_PER_SECOND * 8
    }
}

internal fun callAudioHasStarted(greeting: String, downBytes: Long, upBytes: Long): Boolean =
    downBytes > 0 && (greeting.isBlank() || upBytes > 0)

/** Closing a cancelled worker's pipe is expected; its IOException must not replace the cancellation. */
internal suspend inline fun <T> callPipeIo(action: () -> T): T {
    val context = currentCoroutineContext()
    context.ensureActive()
    val value = try {
        action()
    } catch (closed: IOException) {
        // Still surface real I/O faults while the call is active.
        context.ensureActive()
        throw closed
    }
    // A concurrently closed stream may report EOF instead of throwing.
    context.ensureActive()
    return value
}

internal class CallMediaFailure(message: String) : Exception(message)
