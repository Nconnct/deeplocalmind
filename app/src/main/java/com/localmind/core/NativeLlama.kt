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
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nBatch: Int): Long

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
    external fun nativeFree(handle: Long)
    external fun nativeLastError(): String
}
