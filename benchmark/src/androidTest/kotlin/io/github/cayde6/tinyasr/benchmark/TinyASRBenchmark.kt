package io.github.cayde6.tinyasr.benchmark

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.cayde6.tinyasr.Model
import io.github.cayde6.tinyasr.RecognitionEvent
import io.github.cayde6.tinyasr.Word
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.ceil
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

private const val RATE = 16_000
private const val BEAM = 4
private const val FILE_CHUNK = 4096
private fun now() = SystemClock.elapsedRealtimeNanos()
private fun seconds(start: Long) = (now() - start) / 1_000_000_000.0

/** Limited benchmark WAV reader: signed PCM16, 16 kHz, mono; no resampling. */
private class WaveReader(file: File) : AutoCloseable {
    private val input = RandomAccessFile(file, "r")
    val frames: Long
    private var remaining: Long

    init {
        try {
            fun four(): String = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
            fun u16(): Int = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)
            check(four() == "RIFF") { "Expected RIFF WAV" }
            val riffEnd = 8L + u32()
            check(riffEnd in 12L..input.length() && four() == "WAVE")
            var seenFormat = false
            var length: Long? = null
            while (input.filePointer + 8 <= riffEnd) {
                val type = four()
                val size = u32()
                val start = input.filePointer
                check(size <= riffEnd - start) { "Truncated WAV chunk" }
                if (type == "fmt ") {
                    check(size >= 16)
                    val format = u16()
                    val channels = u16()
                    val sampleRate = u32()
                    u32() // byte rate
                    val blockAlign = u16()
                    val bits = u16()
                    check(format == 1 && channels == 1 && sampleRate == RATE.toLong() && blockAlign == 2 && bits == 16) {
                        "Expected PCM16 LE, mono, 16 kHz"
                    }
                    seenFormat = true
                } else if (type == "data") {
                    check(seenFormat && size > 0 && size % 2L == 0L)
                    length = size / 2L
                    break
                }
                // RIFF chunks are padded to an even number of bytes.
                input.seek(start + size + (size % 2L))
            }
            frames = checkNotNull(length) { "Missing WAV samples" }
            remaining = frames
        } catch (error: Throwable) {
            input.close()
            throw error
        }
    }

    fun next(maxFrames: Int): FloatArray? {
        if (remaining == 0L) return null
        val count = minOf(remaining, maxFrames.toLong()).toInt()
        val bytes = ByteArray(count * 2)
        input.readFully(bytes)
        remaining -= count
        return FloatArray(count) {
            val lo = bytes[it * 2].toInt() and 0xff
            val hi = bytes[it * 2 + 1].toInt() shl 8
            (lo or hi).toShort() / 32768f
        }
    }

    override fun close() = input.close()
}

private fun dist(values: List<Double>): JSONObject {
    check(values.isNotEmpty())
    val sorted = values.sorted()
    val i = sorted.size / 2
    val median = if (sorted.size % 2 == 0) (sorted[i - 1] + sorted[i]) / 2.0 else sorted[i]
    return JSONObject()
        .put("min", sorted.first()).put("median", median)
        .put("p95", sorted[ceil(sorted.size * 0.95).toInt() - 1]).put("max", sorted.last())
}
private fun runRecord(elapsed: Double, duration: Double, words: List<Word>): JSONObject {
    check(words.isNotEmpty()) { "Empty transcript; benchmark cannot report silent/no-output timings" }
    return JSONObject().put("elapsedSeconds", elapsed).put("realTimeFactor", elapsed / duration)
        .put("wordCount", words.size)
}

private fun fileRun(model: Model, wav: File, language: String, duration: Double): JSONObject {
    val start = now()
    val words = mutableListOf<Word>()
    model.makeFileRecognizer(language, BEAM).use { recognizer ->
        WaveReader(wav).use { reader ->
            while (true) words += recognizer.push(reader.next(FILE_CHUNK) ?: break)
        }
        words += recognizer.finish()
    }
    return runRecord(seconds(start), duration, words)
}

private fun streamRun(model: Model, chunks: List<FloatArray>, language: String, duration: Double): JSONObject {
    val words = mutableListOf<Word>()
    val latencies = mutableListOf<Double>()
    var fedFrames = 0L
    var firstCommit: Double? = null
    fun consume(events: List<RecognitionEvent>) {
        for (event in events) {
            when (event) {
                is RecognitionEvent.Commit -> {
                    if (firstCommit == null && event.words.isNotEmpty()) firstCommit = fedFrames / RATE.toDouble()
                    words += event.words
                }
                is RecognitionEvent.Replace -> {
                    words.clear(); words += event.words
                    if (firstCommit == null && words.isNotEmpty()) firstCommit = fedFrames / RATE.toDouble()
                }
                else -> Unit
            }
        }
    }
    val start = now()
    var finalizeMs: Double
    model.makeStreamingRecognizer(language, BEAM, false).use { recognizer ->
        for (chunk in chunks) {
            fedFrames += chunk.size
            val pushStart = now()
            val events = recognizer.push(chunk)
            latencies += seconds(pushStart) * 1000
            consume(events)
        }
        val finishStart = now()
        val finalEvents = recognizer.finish()
        finalizeMs = seconds(finishStart) * 1000
        consume(finalEvents)
    }
    val elapsed = seconds(start)
    return JSONObject()
        .put("run", runRecord(elapsed, duration, words))
        .put("pushLatencyMilliseconds", dist(latencies))
        .put("pushLatencyRawMilliseconds", JSONArray(latencies))
        .put("finalizeMilliseconds", finalizeMs)
        .put("firstCommitInputSeconds", firstCommit ?: JSONObject.NULL)
        .put("pushCount", latencies.size)
}

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

private fun procMemoryBytes(field: String): Long? = runCatching {
    val line = File("/proc/self/status").useLines { lines -> lines.firstOrNull { it.startsWith("$field:") } }
    val kib = line?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toLongOrNull()
    kib?.times(1024)
}.getOrNull()

class TinyASRBenchmark {
    @Test fun benchmark() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val threads = arguments.getString("threads", "4").toInt()
        val repeats = arguments.getString("repeats", "5").toInt()
        val chunkMs = arguments.getString("chunkMs", "200").toInt()
        val language = arguments.getString("language", "en")
        require(threads in 1..64 && repeats in 1..100 && chunkMs in 10..1000)

        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        fun asset(name: String): File = File(context.cacheDir, name).also { file ->
            assets.open(name).use { input -> file.outputStream().use(input::copyTo) }
        }
        val modelFile = asset("en-ru-uk.tzf")
        val vadFile = asset("silero_vad.onnx")
        val wav = asset("english.wav")
        val hashes = JSONObject().put("english.wav", sha256(wav))
            .put("en-ru-uk.tzf", sha256(modelFile)).put("silero_vad.onnx", sha256(vadFile))
        val chunkFrames = RATE * chunkMs / 1000
        val chunks = mutableListOf<FloatArray>()
        WaveReader(wav).use { reader -> while (true) chunks += reader.next(chunkFrames) ?: break }
        val duration = chunks.sumOf { it.size.toLong() } / RATE.toDouble()
        check(duration > 0)

        val rssBeforeLoad = procMemoryBytes("VmRSS")
        val loadTimes = mutableListOf<Double>()
        var last: Model? = null
        repeat(repeats) { i ->
            val start = now()
            val model = Model(modelFile, vadFile, threads = threads)
            loadTimes += seconds(start)
            if (i == repeats - 1) last = model else model.close()
        }
        val files = mutableListOf<JSONObject>()
        val streams = mutableListOf<JSONObject>()
        checkNotNull(last).use { model ->
            // Warm-up both modes, excluded from reported samples.
            fileRun(model, wav, language, duration)
            streamRun(model, chunks, language, duration)
            repeat(repeats) {
                files += fileRun(model, wav, language, duration)
                streams += streamRun(model, chunks, language, duration)
            }
        }
        val memory = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
        val peak = procMemoryBytes("VmHWM")
        val report = JSONObject()
            .put("nativeVersion", Model.nativeVersion)
            .put("androidRelease", Build.VERSION.RELEASE)
            .put("androidSdk", Build.VERSION.SDK_INT)
            .put("hardware", Build.HARDWARE)
            .put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: JSONObject.NULL)
            .put("deviceModel", Build.MODEL)
            .put("guestPhysicalMemoryBytes", memory.totalMem)
            .put("guestLogicalProcessorCount", Runtime.getRuntime().availableProcessors())
            .put("language", language).put("threads", threads).put("beamWidth", BEAM)
            .put("durationSeconds", duration).put("chunkMilliseconds", chunkMs)
            .put("fileChunkFrames", FILE_CHUNK).put("warmupsPerMode", 1).put("repeats", repeats)
            .put("sha256", hashes)
            .put("modelLoadSeconds", JSONArray(loadTimes))
            .put("fileRuns", JSONArray(files)).put("streamingRuns", JSONArray(streams))
            .put("modelLoadSummarySeconds", dist(loadTimes))
            .put("fileSummarySeconds", dist(files.map { it.getDouble("elapsedSeconds") }))
            .put("streamingSummarySeconds", dist(streams.map { it.getJSONObject("run").getDouble("elapsedSeconds") }))
            .put("rssBeforeModelLoadBytes", rssBeforeLoad ?: JSONObject.NULL)
            .put("peakResidentBytes", peak ?: JSONObject.NULL)
        instrumentation.sendStatus(2, Bundle().apply { putString("tinyasr_report", report.toString()) })
    }
}
