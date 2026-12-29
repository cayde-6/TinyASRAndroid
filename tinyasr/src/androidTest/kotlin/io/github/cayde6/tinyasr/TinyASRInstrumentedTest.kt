package io.github.cayde6.tinyasr

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class TinyASRInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().context

    private fun asset(name: String, directory: File = context.cacheDir): File = File(directory, name).also { target ->
        directory.mkdirs()
        context.assets.open(name).use { input -> target.outputStream().use(input::copyTo) }
    }
    private fun loadModel(): Model = Model(asset("en-ru-uk.tzf"), asset("silero_vad.onnx"))
    private fun pcm(name: String = "english.pcm"): FloatArray {
        val data = context.assets.open(name).use { it.readBytes() }
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(buffer.remaining()) { buffer.get() / 32768f }
    }
    private fun checkText(words: List<Word>) {
        val text = Word.render(words).lowercase()
        assertTrue("Unexpected transcript: $text", text.contains("quick") && text.contains("fox") && text.contains("dog"))
        assertTrue(words.isNotEmpty())
        assertTrue(words.all { it.start.isFinite() && it.end.isFinite() && it.start >= 0 && it.end >= it.start })
    }

    @Test fun loadModelAndIdentifyLanguages() {
        assertEquals(10, Model.nativeVersion)
        loadModel().use { model ->
            assertTrue(model.languages.containsAll(listOf("en", "ru", "uk")))
            assertTrue(model.chunkMs > 0)
        }
    }

    @Test fun invalidModelPath() {
        val missing = File(context.cacheDir, "not-a-model")
        assertThrows(IllegalArgumentException::class.java) { Model(missing, missing).close() }
    }

    @Test fun invalidLanguageRejected() {
        loadModel().use { model ->
            assertThrows(IllegalArgumentException::class.java) { model.makeStreamingRecognizer("en,ru").close() }
            assertThrows(IllegalArgumentException::class.java) { model.makeFileRecognizer("zz").close() }
        }
    }

    @Test fun fileRecognition() {
        loadModel().use { model ->
            val pcm = pcm()
            model.makeFileRecognizer("en").use { recognizer ->
                val words = mutableListOf<Word>()
                for (start in pcm.indices step 3200) {
                    words += recognizer.push(pcm.copyOfRange(start, minOf(start + 3200, pcm.size)))
                }
                words += recognizer.finish()
                checkText(words)
                assertThrows(IllegalStateException::class.java) { recognizer.finish() }
            }
        }
    }

    @Test fun russianRecognitionAndUnicodePaths() {
        val directory = File(context.cacheDir, "модель 🎙️")
        Model(asset("en-ru-uk.tzf", directory), asset("silero_vad.onnx", directory)).use { model ->
            model.makeFileRecognizer("ru").use { recognizer ->
                val words = recognizer.push(pcm("russian.pcm")) + recognizer.finish()
                val text = Word.render(words).lowercase()
                assertTrue("Unexpected Russian transcript: $text", text.contains("привет") && text.contains("день"))
            }
        }
    }

    @Test fun streamingRecognition() {
        loadModel().use { model ->
            val pcm = pcm()
            model.makeStreamingRecognizer("en").use { stream ->
                val words = mutableListOf<Word>()
                fun collect(events: List<RecognitionEvent>) {
                    events.forEach {
                        when (it) {
                            is RecognitionEvent.Commit -> words += it.words
                            is RecognitionEvent.Replace -> { words.clear(); words += it.words }
                            else -> Unit
                        }
                    }
                }
                for (start in pcm.indices step 3200)
                    collect(stream.push(pcm.copyOfRange(start, minOf(start + 3200, pcm.size))))
                collect(stream.finish())
                checkText(words)
                assertThrows(IllegalStateException::class.java) { stream.push(floatArrayOf(0f)) }
            }
        }
    }

    @Test fun invalidPcmAndCloseLifecycle() {
        val model = loadModel()
        val stream = model.makeStreamingRecognizer("en")
        model.close()
        assertThrows(IllegalStateException::class.java) { model.makeFileRecognizer("en") }
        assertThrows(IllegalArgumentException::class.java) { stream.push(floatArrayOf(Float.NaN)) }
        assertThrows(IllegalArgumentException::class.java) { stream.push(floatArrayOf(1.1f)) }
        assertTrue(stream.push(floatArrayOf()).isEmpty())
        stream.push(FloatArray(3200))
        stream.finish()
        stream.close()
        stream.close()
        model.close()
        assertThrows(IllegalStateException::class.java) { stream.finish() }
    }

    @Test fun multipleRecognizersRetainModelIndependently() {
        val model = loadModel()
        val file = model.makeFileRecognizer("en")
        val stream = model.makeStreamingRecognizer("en")
        model.close()
        stream.close()
        file.use {
            val output = it.push(pcm()) + it.finish()
            checkText(output)
        }
    }
}
