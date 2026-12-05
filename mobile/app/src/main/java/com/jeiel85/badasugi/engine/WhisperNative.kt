package com.jeiel85.badasugi.engine

/** whisper.cpp JNI (src/main/cpp/whisper_jni.cpp). 처음 쓸 때 라이브러리를 올린다 */
object WhisperNative {
    init {
        System.loadLibrary("badasugi_whisper")
    }

    /** C++ 이 이름(onProgress(I)V)으로 부른다 — proguard-rules.pro 에서 지킨다 */
    fun interface ProgressListener {
        fun onProgress(percent: Int)
    }

    external fun nativeOpen(modelPath: String): Long
    external fun nativeClose(handle: Long)
    external fun nativeAbort(handle: Long)

    /** 각 원소 = Object[]{ Long t0Ms, Long t1Ms, ByteArray utf8 }. 실패 · 중단이면 null */
    external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String, threads: Int, listener: ProgressListener?): Array<Any?>?

    external fun nativeSystemInfo(): String
}
