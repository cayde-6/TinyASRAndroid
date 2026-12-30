package io.github.cayde6.tinyasr

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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

    @Test fun contextValidation() {
        for (score in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { RecognitionContext(score = score) }
        }
        assertThrows(IllegalArgumentException::class.java) { RecognitionContext(title = "a\u0000b") }
        assertThrows(IllegalArgumentException::class.java) { RecognitionContext(description = "a\u0000b") }
        assertThrows(IllegalArgumentException::class.java) { RecognitionContext(caption = "a\u0000b") }
        assertThrows(IllegalArgumentException::class.java) { RecognitionContext.hotwords(listOf("a\u0000b")) }
        assertNull(RecognitionContext().score)
        assertEquals("Xcode | TestFlight", RecognitionContext.hotwords(listOf("Xcode", "TestFlight")).title)
    }

    @Test fun explicitPhrasesAffectFileAndStreamingDecoding() {
        assumeTrue(context.assets.list("")?.contains("context.pcm") == true)
        val audio = pcm("context.pcm")
        val hints = listOf("unit tests", "Xcode", "benchmark", "build", "TestFlight")
        loadModel().use { model ->
            fun file(mode: Int): String = model.makeFileRecognizer("ru").use { file ->
                if (mode != 0) file.setContextPhrases(hints)
                if (mode == 2) file.setContextPhrases(emptyList())
                if (mode == 3) file.setContextPhrases(hints, 1.3f)
                Word.render(file.push(audio) + file.finish())
            }
            fun stream(mode: Int): String = model.makeStreamingRecognizer("ru").use { stream ->
                if (mode != 0) stream.setContextPhrases(hints)
                if (mode == 2) stream.setContextPhrases(emptyList())
                if (mode == 3) stream.setContextPhrases(hints, 1.3f)
                val words = mutableListOf<Word>()
                fun collect(events: List<RecognitionEvent>) {
                    for (event in events) when (event) {
                        is RecognitionEvent.Commit -> words += event.words
                        is RecognitionEvent.Replace -> { words.clear(); words += event.words }
                        else -> Unit
                    }
                }
                for (i in audio.indices step 3200)
                    collect(stream.push(audio.copyOfRange(i, minOf(i + 3200, audio.size))))
                collect(stream.finish())
                Word.render(words)
            }
            for (recognize in listOf(::file, ::stream)) {
                val baseline = recognize(0)
                val biased = recognize(1)
                assertTrue(biased.isNotBlank())
                assertNotEquals("Explicit phrases should affect the pinned fixture", baseline, biased)
                assertEquals(baseline, recognize(2))
                assertEquals(biased, recognize(3))
            }
            model.makeFileRecognizer("ru").use { file ->
                assertThrows(IllegalArgumentException::class.java) { file.setContextPhrases(List(65) { "a" }) }
                assertThrows(IllegalArgumentException::class.java) { file.setContextPhrases(listOf(" \t")) }
                assertThrows(IllegalArgumentException::class.java) { file.setContextPhrases(listOf("a\u0000b")) }
                assertThrows(IllegalArgumentException::class.java) { file.setContextPhrases(hints, Float.NaN) }
                file.setContextPhrases(List(64) { "Xcode" })
                file.finish()
                assertThrows(IllegalStateException::class.java) { file.setContextPhrases(hints) }
            }
            model.makeStreamingRecognizer("ru").use { stream ->
                for (score in listOf(0f, -1f, Float.POSITIVE_INFINITY))
                    assertThrows(IllegalArgumentException::class.java) { stream.setContextPhrases(hints, score) }
                stream.close()
                assertThrows(IllegalStateException::class.java) { stream.setContextPhrases(hints) }
            }
        }
    }

    @Test fun contextFileRecognitionAndClear() {
        assumeTrue("Generate the optional context fixture with Scripts/make-context-fixture.sh",
            context.assets.list("")?.contains("context.pcm") == true)
        val audio = pcm("context.pcm")
        val hint = RecognitionContext.hotwords(listOf("unit tests", "Xcode", "benchmark", "build", "TestFlight"))
        loadModel().use { model ->
            fun recognize(context: RecognitionContext?, clear: Boolean = false, setAfterCreation: Boolean = false): String =
                model.makeFileRecognizer("ru", context = if (setAfterCreation) null else context).use { recognizer ->
                    if (setAfterCreation) recognizer.setContext(context)
                    if (clear) {
                        // Full Unicode, including supplementary characters, passes the UTF-8 JNI boundary.
                        recognizer.setContext(RecognitionContext("Разработка 🎙️", "Описание", "Xcode"))
                        recognizer.setContext(null)
                    }
                    val words = recognizer.push(audio) + recognizer.finish()
                    assertTrue(words.isNotEmpty())
                    assertTrue(words.all { it.end >= it.start && it.start >= 0 })
                    assertThrows(IllegalStateException::class.java) { recognizer.setContext(hint) }
                    Word.render(words)
                }
            val baseline = recognize(null)
            val biased = recognize(hint)
            val updated = recognize(hint.copy(score = 1.3f), setAfterCreation = true)
            val cleared = recognize(hint, clear = true)
            println("TinyASR file context baseline=$baseline; biased=$biased; cleared=$cleared")
            // This is a pinned synthetic fixture, not a generic accuracy guarantee.
            assertNotEquals("Context must actually influence the decoder", baseline, biased)
            assertTrue("Expected terms in $biased", listOf("unit tests", "xcode", "benchmark", "build", "testflight")
                .all { biased.lowercase().contains(it) })
            assertEquals("The setter must apply context independently of the constructor", biased, updated)
            assertEquals("Clearing context before audio must restore the baseline", baseline, cleared)
            assertEquals("Context must not leak into new recognizers", baseline, recognize(null))
        }
    }

    @Test fun contextStreamingRecognitionAndClear() {
        assumeTrue("Generate the optional context fixture with Scripts/make-context-fixture.sh",
            context.assets.list("")?.contains("context.pcm") == true)
        val audio = pcm("context.pcm")
        val hint = RecognitionContext.hotwords(listOf("unit tests", "Xcode", "benchmark", "build", "TestFlight"))
        loadModel().use { model ->
            fun recognize(context: RecognitionContext?, clear: Boolean = false, setAfterCreation: Boolean = false): String =
                model.makeStreamingRecognizer("ru", context = if (setAfterCreation) null else context).use { stream ->
                    if (setAfterCreation) stream.setContext(context)
                    if (clear) {
                        stream.setContext(RecognitionContext("Разработка 🎙️", "Описание", "Xcode"))
                        stream.setContext(RecognitionContext())
                    }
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
                    for (start in audio.indices step 3200)
                        collect(stream.push(audio.copyOfRange(start, minOf(start + 3200, audio.size))))
                    collect(stream.finish())
                    assertTrue(words.isNotEmpty())
                    assertTrue(words.all { it.end >= it.start && it.start >= 0 })
                    assertThrows(IllegalStateException::class.java) { stream.setContext(hint) }
                    Word.render(words)
                }
            val baseline = recognize(null)
            val biased = recognize(hint)
            val updated = recognize(hint.copy(score = 1.3f), setAfterCreation = true)
            val cleared = recognize(hint, clear = true)
            println("TinyASR stream context baseline=$baseline; biased=$biased; cleared=$cleared")
            // This is a pinned synthetic fixture, not a generic accuracy guarantee.
            assertNotEquals("Context must actually influence the decoder", baseline, biased)
            assertTrue("Expected terms in $biased", listOf("unit tests", "xcode", "benchmark", "build", "testflight")
                .all { biased.lowercase().contains(it) })
            assertEquals("The setter must apply context independently of the constructor", biased, updated)
            assertEquals("Clearing context before audio must restore the baseline", baseline, cleared)
            assertEquals("Context must not leak into new recognizers", baseline, recognize(null))
        }
    }

    @Test fun invalidPcmAndCloseLifecycle() {
        val model = loadModel()
        val stream = model.makeStreamingRecognizer("en")
        model.close()
        assertThrows(IllegalStateException::class.java) { model.makeFileRecognizer("en") }
        stream.setContext(RecognitionContext.hotwords(listOf("TinyASR", "разработка 🎙️")))
        stream.setContext(null)
        assertThrows(IllegalArgumentException::class.java) { stream.push(floatArrayOf(Float.NaN)) }
        assertThrows(IllegalArgumentException::class.java) { stream.push(floatArrayOf(1.1f)) }
        assertTrue(stream.push(floatArrayOf()).isEmpty())
        stream.push(FloatArray(3200))
        stream.finish()
        stream.close()
        stream.close()
        model.close()
        assertThrows(IllegalStateException::class.java) { stream.finish() }
        assertThrows(IllegalStateException::class.java) { stream.setContext(null) }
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
        assertThrows(IllegalStateException::class.java) { file.setContext(null) }
    }
}
