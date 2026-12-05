package com.jeiel85.badasugi.engine

import android.content.Context
import java.io.File

/**
 * 휴대폰에서 쓰는 whisper.cpp 모델. 크기 · SHA-256 은 Hugging Face(ggerganov/whisper.cpp)의 LFS 값을
 * 2026-12-05 에 확인해 고정했다 — 받은 파일이 다르면 쓰지 않는다.
 */
enum class WhisperModel(
    val id: String,
    val label: String,
    val note: String,
    val fileName: String,
    val bytes: Long,
    val sha256: String,
) {
    BASE(
        id = "base-q5_1",
        label = "기본",
        note = "가볍고 빨라요",
        fileName = "ggml-base-q5_1.bin",
        bytes = 59_707_625L,
        sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898",
    ),
    SMALL(
        id = "small-q5_1",
        label = "정확",
        note = "더 정확하지만 느리고 저장 공간을 더 써요",
        fileName = "ggml-small-q5_1.bin",
        bytes = 190_085_487L,
        sha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb",
    );

    val url: String get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName"

    fun file(context: Context): File = File(dir(context), fileName)

    /** 다 받아 확인까지 끝났는지 (확인을 마친 파일만 최종 이름으로 옮긴다) */
    fun isReady(context: Context): Boolean = file(context).let { it.isFile && it.length() == bytes }

    companion object {
        fun dir(context: Context): File = File(context.filesDir, "models").apply { mkdirs() }
        fun byId(id: String?): WhisperModel = entries.firstOrNull { it.id == id } ?: BASE
    }
}
