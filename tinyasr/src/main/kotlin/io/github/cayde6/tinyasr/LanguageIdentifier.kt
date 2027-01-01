package io.github.cayde6.tinyasr

import java.io.Closeable
import java.io.File

data class DetectedLanguage(val language: String, val probability: Float)

/**
 * Offline spoken language identification (upstream tinylid).
 * Input audio must be mono 16 kHz float PCM in [-1, 1]; only speech found by the
 * loaded Silero VAD is used and the first 30 seconds are considered.
 */
class LanguageIdentifier @JvmOverloads constructor(
    modelFile: File,
    vadFile: File,
    threads: Int = 1,
) : Closeable {
    private val lock = Any()
    private var handle: Long = Native.lidLoad(modelFile.readBytes(), vadFile.readBytes(), threads)

    init {
        if (handle == 0L) throw IllegalArgumentException("Invalid tinylid model")
    }

    /** Returns null when no speech or no known candidate language is found. */
    fun detect(pcm: FloatArray, candidates: List<String>): DetectedLanguage? {
        require(candidates.isNotEmpty()) { "candidates must not be empty" }
        synchronized(lock) {
            check(handle != 0L) { "LanguageIdentifier is closed" }
            val out = Native.lidDetect(
                handle,
                pcm,
                candidates.joinToString(",").toByteArray(Charsets.UTF_8),
            )
            if (out.isEmpty()) return null
            val text = out.toString(Charsets.UTF_8)
            val sep = text.lastIndexOf('\n')
            require(sep > 0) { "Invalid tinylid output" }
            val probability = text.substring(sep + 1).toFloatOrNull() ?: 0f
            return DetectedLanguage(text.substring(0, sep), probability)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                Native.lidFree(handle)
                handle = 0L
            }
        }
    }
}
