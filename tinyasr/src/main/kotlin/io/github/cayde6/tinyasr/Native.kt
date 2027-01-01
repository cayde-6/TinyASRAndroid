package io.github.cayde6.tinyasr

/** Native ABI boundary. No handles escape the public wrapper. */
internal object Native {
    init { System.loadLibrary("tinyasr_jni") }
    external fun version(): Int
    external fun load(asrPath: ByteArray, vadPath: ByteArray, paraPath: ByteArray?, threads: Int): Long
    external fun freeModel(handle: Long)
    external fun languages(handle: Long): Array<ByteArray>
    external fun chunkMs(handle: Long): Int
    external fun createStream(model: Long, language: ByteArray, beam: Int, lowCpu: Boolean): Long
    external fun streamSetContext(handle: Long, title: ByteArray?, description: ByteArray?, caption: ByteArray?, score: Float)
    external fun streamSetContextPhrases(handle: Long, phrases: Array<ByteArray>, score: Float)
    external fun streamPush(handle: Long, pcm: FloatArray): ByteArray
    external fun streamFinish(handle: Long): ByteArray
    external fun freeStream(handle: Long)
    external fun createFile(model: Long, language: ByteArray, beam: Int): Long
    external fun fileSetContext(handle: Long, title: ByteArray?, description: ByteArray?, caption: ByteArray?, score: Float)
    external fun fileSetContextPhrases(handle: Long, phrases: Array<ByteArray>, score: Float)
    external fun filePush(handle: Long, pcm: FloatArray)
    external fun fileFinish(handle: Long)
    external fun fileNext(handle: Long): ByteArray?
    external fun freeFile(handle: Long)
    external fun lidLoad(model: ByteArray, vad: ByteArray, threads: Int): Long
    external fun lidFree(handle: Long)
    external fun lidDetect(handle: Long, pcm: FloatArray, candidates: ByteArray): ByteArray
}
