package com.localmind.core

/** Receives generated text as raw UTF-8 bytes (always whole characters). */
fun interface TokenSink {
    fun onBytes(bytes: ByteArray)
}

/** JNI bridge to llama.cpp (see app/src/main/cpp/llama_jni.cpp). */
object NativeLlama {
    init {
        System.loadLibrary("localmind_llama")
    }

    /** Returns a handle, or 0 if the model could not be loaded. */
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nBatch: Int, big: Boolean): Long

    /** Returns the number of generated tokens, or a negative error code. */
    external fun nativeGenerate(
        handle: Long,
        prompt: ByteArray,
        maxNew: Int,
        temp: Float,
        topK: Int,
        topP: Float,
        sink: TokenSink,
    ): Int

    external fun nativeStop(handle: Long)

    /** Drops the mapped model pages from RAM; they are re-read from storage when needed. */
    external fun nativeTrim(handle: Long)
    external fun nativeFree(handle: Long)
    external fun nativeLastError(): String
}
