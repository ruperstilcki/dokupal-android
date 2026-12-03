package com.example.dokuflow.ui.viewer

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.dokuflow.pdf.PdfTextReader
import com.example.dokuflow.pdf.SpeechText
import com.example.dokuflow.pdf.ToolException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether the document can be read aloud; decided once its text has been sampled. */
enum class ReadAloudAvailability {
    CHECKING,
    AVAILABLE,
    /** No text layer (a scan): offer OCR instead. */
    NO_TEXT,
    /** Cyrillic text, or text that cannot be extracted (e.g. password protected): no button. */
    HIDDEN,
}

enum class ReadAloudError { NO_ENGINE, UNREADABLE }

data class ReadAloudState(
    /** The player bar is shown. */
    val active: Boolean = false,
    /** Zero-based page being read. */
    val page: Int = 0,
    val playing: Boolean = false,
    /** Waiting for the speech engine or the page text. */
    val preparing: Boolean = false,
    val speed: Float = 1f,
    /** Reached the end of the document. */
    val finished: Boolean = false,
    val error: ReadAloudError? = null,
)

/**
 * Reads a PDF aloud page by page with the system text-to-speech engine. All methods are called
 * on the main thread; engine callbacks are moved there through [scope].
 */
class ReadAloudController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val openReader: suspend () -> PdfTextReader,
) {
    private val _state = MutableStateFlow(ReadAloudState())
    val state: StateFlow<ReadAloudState> = _state.asStateFlow()

    private var engine: TextToSpeech? = null
    private var engineInit: Deferred<TextToSpeech?>? = null
    private var reader: PdfTextReader? = null
    private var job: Job? = null

    /** Bumped whenever queued speech is dropped, so late callbacks from it are ignored. */
    private var generation = 0
    private var chunkCount = 0
    private var chunkIndex = 0

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) {
            scope.launch { onUtterance(utteranceId, done = false) }
        }

        override fun onDone(utteranceId: String) {
            scope.launch { onUtterance(utteranceId, done = true) }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String) {
            scope.launch { if (parse(utteranceId)?.first == generation) fail(ReadAloudError.NO_ENGINE) }
        }

        override fun onError(utteranceId: String, errorCode: Int) {
            scope.launch { if (parse(utteranceId)?.first == generation) fail(ReadAloudError.NO_ENGINE) }
        }
    }

    /** Starts reading at zero-based [page]. */
    fun start(page: Int) = speakFrom(page, 0)

    fun pause() {
        if (!_state.value.playing) return
        dropQueue()
        _state.update { it.copy(playing = false, preparing = false) }
    }

    /** Continues where [pause] stopped (at the start of the interrupted sentence group). */
    fun resume() {
        val s = _state.value
        if (s.finished) speakFrom(s.page, 0) else speakFrom(s.page, chunkIndex)
    }

    fun nextPage() = speakFrom(_state.value.page + 1, 0)

    fun previousPage() = speakFrom((_state.value.page - 1).coerceAtLeast(0), 0)

    fun setSpeed(speed: Float) {
        _state.update { it.copy(speed = speed) }
        engine?.setSpeechRate(speed)
        // Queued speech keeps its old rate; restart the current piece so the change is heard now.
        if (_state.value.playing) speakFrom(_state.value.page, chunkIndex)
    }

    /** Stops reading and hides the player. */
    fun stop() {
        dropQueue()
        reader?.close()
        reader = null
        _state.update { ReadAloudState(speed = it.speed) }
    }

    /** Frees the speech engine; the controller cannot be used afterwards. */
    fun release() {
        stop()
        engineInit?.cancel()
        engineInit = null
        engine?.shutdown()
        engine = null
    }

    private fun dropQueue() {
        generation++
        job?.cancel()
        job = null
        engine?.stop()
    }

    private fun speakFrom(page: Int, fromChunk: Int) {
        dropQueue()
        val generation = generation
        _state.update { it.copy(active = true, page = page, playing = true, preparing = true, finished = false, error = null) }
        job = scope.launch {
            val tts = engine() ?: return@launch fail(ReadAloudError.NO_ENGINE)
            val document = reader ?: try {
                openReader().also { reader = it }
            } catch (_: ToolException) {
                return@launch fail(ReadAloudError.UNREADABLE)
            }
            var current = page
            var start = fromChunk
            while (current < document.pageCount) {
                val pieces = withContext(Dispatchers.IO) { SpeechText.chunks(document.pageText(current)) }
                if (generation != this@ReadAloudController.generation) return@launch
                if (pieces.size > start) {
                    chunkCount = pieces.size
                    chunkIndex = start
                    _state.update { it.copy(page = current, preparing = false) }
                    tts.setSpeechRate(_state.value.speed)
                    for (i in start until pieces.size) {
                        val mode = if (i == start) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                        tts.speak(pieces[i], mode, null, "$generation:$current:$i")
                    }
                    return@launch
                }
                // Pages without text (pictures, blank pages) are skipped.
                current++
                start = 0
            }
            _state.update { it.copy(page = (document.pageCount - 1).coerceAtLeast(0), playing = false, preparing = false, finished = true) }
        }
    }

    private fun onUtterance(id: String, done: Boolean) {
        val (gen, page, index) = parse(id) ?: return
        if (gen != generation) return
        chunkIndex = index
        if (done && index == chunkCount - 1) speakFrom(page + 1, 0)
    }

    private fun fail(error: ReadAloudError) {
        dropQueue()
        _state.update { it.copy(playing = false, preparing = false, error = error) }
    }

    /** The engine once it is ready, or null when the device has no working text-to-speech. */
    private suspend fun engine(): TextToSpeech? {
        engine?.let { return it }
        // Shared, so quick play/pause taps don't start several engines.
        val init = engineInit ?: scope.async { createEngine() }.also { engineInit = it }
        return init.await()
    }

    private suspend fun createEngine(): TextToSpeech? {
        val ready = CompletableDeferred<Boolean>()
        val tts = TextToSpeech(context.applicationContext) { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        val ok = try {
            ready.await()
        } catch (e: CancellationException) {
            tts.shutdown()
            throw e
        }
        if (!ok) {
            tts.shutdown()
            engineInit = null // Try again next time, e.g. after the user installs an engine.
            return null
        }
        tts.setOnUtteranceProgressListener(listener)
        engine = tts
        return tts
    }

    private fun parse(id: String): Triple<Int, Int, Int>? {
        val parts = id.split(':')
        if (parts.size != 3) return null
        val (a, b, c) = parts.map { it.toIntOrNull() ?: return null }
        return Triple(a, b, c)
    }

    companion object {
        val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
    }
}
