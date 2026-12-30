package io.github.cayde6.tinyasr

import java.io.Closeable
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** A timed output unit. Some languages use characters instead of words. */
data class Word(val text: String, val start: Double, val end: Double, val join: Boolean = false) {
    companion object {
        @JvmStatic fun render(words: Iterable<Word>): String = buildString {
            for (word in words) {
                if (isNotEmpty() && !word.join) append(' ')
                append(word.text)
            }
        }
    }
}

/**
 * Optional, local decoder bias towards likely names or specialized terms in the selected
 * recognition language. Title has highest priority, followed by caption and description.
 * The native engine extracts rare/OOV candidates, filters common words and may ignore hints
 * it cannot encode. This is not exact vocabulary injection or a guarantee of recognition.
 *
 * A null score uses the native default. An explicit score must be finite and positive;
 * stronger bias may increase incorrect guesses. All-null or blank text clears biasing.
 */
data class RecognitionContext @JvmOverloads constructor(
    val title: String? = null,
    val description: String? = null,
    val caption: String? = null,
    val score: Float? = null
) {
    init {
        require(score == null || (score.isFinite() && score > 0f)) {
            "Context score must be finite and positive"
        }
        listOfNotNull(title, description, caption).forEach {
            require('\u0000' !in it) { "NUL is not allowed in context text" }
        }
    }

    companion object {
        /**
         * Convenience for likely words or phrases, sent as prioritized title text.
         * Extraction and tokenization are still performed by the native engine;
         * supplying a phrase does not force it to appear in the transcript.
         */
        @JvmStatic
        @JvmOverloads
        fun hotwords(words: List<String>, score: Float? = null): RecognitionContext =
            RecognitionContext(title = words.joinToString(" | "), score = score)
    }
}

/** A streaming event; Replace can supersede earlier committed words. */
sealed interface RecognitionEvent {
    data class Commit(val words: List<Word>) : RecognitionEvent
    data class Replace(val words: List<Word>) : RecognitionEvent
    data class Partial(val open: List<Word>, val tail: List<Word>) : RecognitionEvent
    data class EndOfUtterance(val at: Double, val probability: Double) : RecognitionEvent
    /** Preserve events from future compatible native engines. */
    data class Unknown(val type: String, val json: String) : RecognitionEvent
}

private fun words(array: JSONArray): List<Word> = List(array.length()) {
    val obj = array.getJSONObject(it)
    Word(obj.getString("text"), obj.getDouble("start"), obj.getDouble("end"), obj.optBoolean("join"))
}
private fun decodeWords(bytes: ByteArray) = words(JSONArray(bytes.toString(Charsets.UTF_8)))
private fun decodeEvents(bytes: ByteArray): List<RecognitionEvent> {
    val array = JSONArray(bytes.toString(Charsets.UTF_8))
    return List(array.length()) {
        val obj = array.getJSONObject(it)
        when (val type = obj.getString("type")) {
            "commit" -> RecognitionEvent.Commit(words(obj.getJSONArray("words")))
            "replace" -> RecognitionEvent.Replace(words(obj.getJSONArray("words")))
            "partial" -> RecognitionEvent.Partial(words(obj.getJSONArray("open")), words(obj.getJSONArray("tail")))
            "eou" -> RecognitionEvent.EndOfUtterance(obj.getDouble("at"), obj.getDouble("p"))
            else -> RecognitionEvent.Unknown(type, obj.toString())
        }
    }
}

private fun cString(value: String): ByteArray {
    require('\u0000' !in value) { "NUL is not allowed" }
    return value.toByteArray(Charsets.UTF_8)
}
private fun applyStreamContext(handle: Long, context: RecognitionContext?) {
    Native.streamSetContext(handle, context?.title?.let(::cString), context?.description?.let(::cString),
        context?.caption?.let(::cString), context?.score ?: 0f)
}
private fun applyFileContext(handle: Long, context: RecognitionContext?) {
    Native.fileSetContext(handle, context?.title?.let(::cString), context?.description?.let(::cString),
        context?.caption?.let(::cString), context?.score ?: 0f)
}
private fun encodeContextPhrases(phrases: List<String>, score: Float?): Array<ByteArray> {
    require(score == null || (score.isFinite() && score > 0f)) { "Context score must be finite and positive" }
    val snapshot = phrases.toList()
    require(snapshot.size <= 64) { "At most 64 context phrases may be supplied" }
    return snapshot.map { phrase ->
        require(!phrase.isNullOrBlank()) { "Context phrase must not be blank or null" }
        cString(phrase)
    }.toTypedArray()
}
private fun validatePcm(pcm: FloatArray) {
    require(pcm.all { it.isFinite() && it in -1f..1f }) { "Expected finite mono 16 kHz PCM in [-1, 1]" }
}
private fun validateBeam(beam: Int) { require(beam in 0..64) { "Beam width must be in 0..64" } }

/**
 * A native model loaded from decompressed local files. Explicitly close resources using use { }.
 * Closing a model prevents new recognizers; previously created recognizers retain its native
 * memory until they close. Each recognizer serializes calls; the model supports multiple recognizers.
 */
class Model @JvmOverloads constructor(
    asrFile: File,
    vadFile: File,
    paragraphFile: File? = null,
    threads: Int = 1
) : Closeable {
    private val lock = Any()
    private var nativeHandle: Long
    private var closed = false
    private var children = 0
    init {
        require(threads in 1..64) { "Thread count must be in 1..64" }
        nativeHandle = Native.load(cString(asrFile.absolutePath), cString(vadFile.absolutePath),
            paragraphFile?.let { cString(it.absolutePath) }, threads)
        check(nativeHandle != 0L)
    }

    companion object {
        @JvmStatic val nativeVersion: Int get() = Native.version()
    }

    val languages: List<String> get() = synchronized(lock) {
        check(!closed) { "Model is closed" }
        Native.languages(nativeHandle).map { it.toString(Charsets.UTF_8) }
    }
    val chunkMs: Int get() = synchronized(lock) {
        check(!closed) { "Model is closed" }
        Native.chunkMs(nativeHandle)
    }

    @JvmOverloads
    fun makeStreamingRecognizer(language: String, beamWidth: Int = 4, lowCpu: Boolean = false): StreamingRecognizer =
        makeStreamingRecognizer(language, beamWidth, lowCpu, context = null)

    /** Create a live recognizer with context applied before any audio is processed. */
    @JvmOverloads
    fun makeStreamingRecognizer(
        language: String, beamWidth: Int = 4, lowCpu: Boolean = false, context: RecognitionContext?
    ): StreamingRecognizer = synchronized(lock) {
        check(!closed) { "Model is closed" }
        validateBeam(beamWidth)
        val handle = Native.createStream(nativeHandle, cString(language), beamWidth, lowCpu)
        check(handle != 0L)
        try {
            if (context != null) applyStreamContext(handle, context)
        } catch (error: Throwable) {
            Native.freeStream(handle)
            throw error
        }
        children++
        StreamingRecognizer(this, handle)
    }

    @JvmOverloads
    fun makeFileRecognizer(language: String, beamWidth: Int = 4): FileRecognizer =
        makeFileRecognizer(language, beamWidth, context = null)

    /** Create a file recognizer with context applied before any audio is processed. */
    @JvmOverloads
    fun makeFileRecognizer(language: String, beamWidth: Int = 4, context: RecognitionContext?): FileRecognizer = synchronized(lock) {
        check(!closed) { "Model is closed" }
        validateBeam(beamWidth)
        val handle = Native.createFile(nativeHandle, cString(language), beamWidth)
        check(handle != 0L)
        try {
            if (context != null) applyFileContext(handle, context)
        } catch (error: Throwable) {
            Native.freeFile(handle)
            throw error
        }
        children++
        FileRecognizer(this, handle)
    }

    internal fun releaseChild() = synchronized(lock) {
        check(children > 0)
        children--
        freeIfUnused()
    }
    private fun freeIfUnused() {
        if (closed && children == 0 && nativeHandle != 0L) {
            Native.freeModel(nativeHandle)
            nativeHandle = 0
        }
    }
    override fun close() = synchronized(lock) {
        closed = true
        freeIfUnused()
    }
}

/** For live audio. Pass finite 16 kHz mono float PCM, e.g. from AudioRecord. */
class StreamingRecognizer internal constructor(private val model: Model, private var handle: Long) : Closeable {
    private val lock = Any()
    private var finished = false
    private fun checkActive() {
        check(handle != 0L) { "Recognizer is closed" }
        check(!finished) { "Recognition already finished" }
    }
    /**
     * Replace the session's context for subsequent full-context re-decodes.
     * Call before the first push for consistent behavior; null clears the hints.
     * Previously delivered events are not replayed or guaranteed to change.
     * Throws if finished or closed.
     */
    fun setContext(context: RecognitionContext?) = synchronized(lock) {
        checkActive()
        applyStreamContext(handle, context)
    }
    /**
     * Bias the selected language decoder with up to 64 explicit words or phrases.
     * Call before pushing audio. An empty list clears either form of context.
     * Null score uses the native default (1.3). The native engine can skip phrases
     * it cannot encode; recognition is not guaranteed.
     */
    @JvmOverloads
    fun setContextPhrases(phrases: List<String>, score: Float? = null) = synchronized(lock) {
        checkActive()
        Native.streamSetContextPhrases(handle, encodeContextPhrases(phrases, score), score ?: 0f)
    }
    fun push(pcm: FloatArray): List<RecognitionEvent> = synchronized(lock) {
        checkActive()
        validatePcm(pcm)
        if (pcm.isEmpty()) emptyList() else decodeEvents(Native.streamPush(handle, pcm))
    }
    fun finish(): List<RecognitionEvent> = synchronized(lock) {
        checkActive()
        finished = true
        decodeEvents(Native.streamFinish(handle))
    }
    override fun close() = synchronized(lock) {
        if (handle != 0L) {
            Native.freeStream(handle)
            handle = 0
            model.releaseChild()
        }
    }
}

/** For recorded audio. Pass chunks, drain words after each push and after finish. */
class FileRecognizer internal constructor(private val model: Model, private var handle: Long) : Closeable {
    private val lock = Any()
    private var finished = false
    private fun checkActive() {
        check(handle != 0L) { "Recognizer is closed" }
        check(!finished) { "Recognition already finished" }
    }
    /**
     * Replace this file recognizer's context for subsequent decoding.
     * Call before the first push for consistent behavior; null clears the hints.
     * Previously delivered words are not replayed or changed. Throws if finished or closed.
     */
    fun setContext(context: RecognitionContext?) = synchronized(lock) {
        checkActive()
        applyFileContext(handle, context)
    }
    /**
     * Bias the selected language decoder with up to 64 explicit words or phrases.
     * Call before pushing audio. An empty list clears either form of context.
     * Null score uses the native default (1.3). The native engine can skip phrases
     * it cannot encode; recognition is not guaranteed.
     */
    @JvmOverloads
    fun setContextPhrases(phrases: List<String>, score: Float? = null) = synchronized(lock) {
        checkActive()
        Native.fileSetContextPhrases(handle, encodeContextPhrases(phrases, score), score ?: 0f)
    }
    fun push(pcm: FloatArray): List<Word> = synchronized(lock) {
        checkActive()
        validatePcm(pcm)
        if (pcm.isNotEmpty()) Native.filePush(handle, pcm)
        drain()
    }
    fun finish(): List<Word> = synchronized(lock) {
        checkActive()
        finished = true
        Native.fileFinish(handle)
        drain()
    }
    private fun drain(): List<Word> = buildList {
        while (true) addAll(decodeWords(Native.fileNext(handle) ?: break))
    }
    override fun close() = synchronized(lock) {
        if (handle != 0L) {
            Native.freeFile(handle)
            handle = 0
            model.releaseChild()
        }
    }
}
