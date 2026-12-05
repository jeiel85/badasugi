package com.jeiel85.badasugi.engine

import java.io.InputStream
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.floor

/** 받아 적기에 쓰는 오디오: 16 kHz · mono · 16-bit little-endian */
const val SAMPLE_RATE = 16_000

/**
 * 여러 채널 · 아무 표본율의 PCM 을 16 kHz mono 로 바꾼다 (선형 보간, 버퍼를 넘어 이어짐).
 * 회의 음성 받아 적기에는 이 정도 품질이면 충분하다.
 */
class Resampler(private val inRate: Int, private val channels: Int, private val outRate: Int = SAMPLE_RATE) {
    init {
        require(inRate > 0 && channels > 0 && outRate > 0)
    }

    private val step = inRate.toDouble() / outRate
    private var pos = 0.0
    private var last = 0f
    private var started = false

    /** [pcm] 앞쪽 [len] 개(인터리브된 표본 수)를 넣고, 새로 나온 16 kHz 표본을 돌려준다 */
    fun process(pcm: ShortArray, len: Int = pcm.size): ShortArray {
        val frames = len / channels
        if (frames == 0) return ShortArray(0)
        fun mono(i: Int): Float {
            if (i < 0) return last
            var s = 0f
            val base = i * channels
            for (c in 0 until channels) s += pcm[base + c]
            return s / channels
        }
        if (!started) {
            started = true
            last = mono(0)
        }
        val out = ShortArray(ceil((frames + 1) / step).toInt() + 2)
        var n = 0
        while (true) {
            val i = floor(pos).toInt()
            if (i + 1 > frames - 1) break
            val a = mono(i)
            val b = mono(i + 1)
            val v = a + (b - a) * (pos - i).toFloat()
            out[n++] = v.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            pos += step
        }
        last = mono(frames - 1)
        pos -= frames
        return if (n == out.size) out else out.copyOf(n)
    }
}

object Pcm {
    fun writeLe(out: OutputStream, samples: ShortArray, len: Int = samples.size) {
        val buf = ByteArray(len * 2)
        for (i in 0 until len) {
            val v = samples[i].toInt()
            buf[i * 2] = (v and 0xff).toByte()
            buf[i * 2 + 1] = (v shr 8 and 0xff).toByte()
        }
        out.write(buf)
    }

    fun toFloat(samples: ShortArray): FloatArray = FloatArray(samples.size) { samples[it] / 32768f }

    /** 16-bit 표본 [len] 개를 읽는다. 끝에 닿으면 읽은 만큼 */
    fun readLe(input: InputStream, dest: ShortArray, offset: Int, len: Int): Int {
        val bytes = ByteArray(len * 2)
        var got = 0
        while (got < bytes.size) {
            val r = input.read(bytes, got, bytes.size - got)
            if (r < 0) break
            got += r
        }
        val n = got / 2
        for (i in 0 until n) {
            dest[offset + i] = ((bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
        }
        return n
    }
}

/**
 * 긴 녹음을 조각으로 나눈다. 조각은 [maxSamples] 를 넘지 않고, 끝 [searchSamples] 안에서
 * 가장 조용한 곳에서 끊어 말이 중간에 잘리는 일을 줄인다. 모든 표본은 정확히 한 번씩 나온다.
 */
class PcmChunks(
    private val input: InputStream,
    private val maxSamples: Int,
    private val searchSamples: Int = SAMPLE_RATE * 2,
    private val frameSamples: Int = SAMPLE_RATE / 50,
) : Iterator<ShortArray> {
    init {
        require(maxSamples > frameSamples * 2) { "조각이 너무 짧아요" }
    }

    private val buf = ShortArray(maxSamples)
    private var filled = 0
    private var eof = false

    private fun fill() {
        if (eof || filled == maxSamples) return
        val n = Pcm.readLe(input, buf, filled, maxSamples - filled)
        filled += n
        if (filled < maxSamples) eof = true
    }

    override fun hasNext(): Boolean {
        fill()
        return filled > 0
    }

    override fun next(): ShortArray {
        if (!hasNext()) throw NoSuchElementException()
        val cut = if (eof) filled else splitPoint(buf, filled, searchSamples, frameSamples)
        val chunk = buf.copyOf(cut)
        System.arraycopy(buf, cut, buf, 0, filled - cut)
        filled -= cut
        return chunk
    }

    companion object {
        /** [window] 의 앞 [length] 개 중 어디서 끊을지 — 끝 [search] 안에서 에너지가 가장 낮은 프레임의 가운데 */
        fun splitPoint(window: ShortArray, length: Int, search: Int, frame: Int): Int {
            if (length <= frame * 2) return length
            val from = (length - search).coerceAtLeast(frame)
            var best = length
            var bestEnergy = Double.MAX_VALUE
            val hop = (frame / 2).coerceAtLeast(1)
            var start = from
            while (start + frame <= length) {
                var e = 0.0
                for (i in start until start + frame) {
                    val v = window[i].toDouble()
                    e += v * v
                }
                if (e < bestEnergy) {
                    bestEnergy = e
                    best = start + frame / 2
                }
                start += hop
            }
            return best.coerceIn(1, length)
        }
    }
}

object Wav {
    /** 16-bit PCM WAV 머리 (44 바이트) */
    fun header(dataBytes: Long, sampleRate: Int = SAMPLE_RATE, channels: Int = 1, bits: Int = 16): ByteArray {
        val byteRate = sampleRate * channels * bits / 8
        val h = ByteArray(44)
        fun str(at: Int, s: String) = s.forEachIndexed { i, c -> h[at + i] = c.code.toByte() }
        fun int(at: Int, v: Long) { for (i in 0..3) h[at + i] = (v shr (8 * i) and 0xff).toByte() }
        fun short(at: Int, v: Int) { h[at] = (v and 0xff).toByte(); h[at + 1] = (v shr 8 and 0xff).toByte() }
        str(0, "RIFF"); int(4, 36 + dataBytes); str(8, "WAVE")
        str(12, "fmt "); int(16, 16); short(20, 1); short(22, channels)
        int(24, sampleRate.toLong()); int(28, byteRate.toLong()); short(32, channels * bits / 8); short(34, bits)
        str(36, "data"); int(40, dataBytes)
        return h
    }

    fun bytes(samples: ShortArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(44 + samples.size * 2)
        out.write(header(samples.size * 2L))
        Pcm.writeLe(out, samples)
        return out.toByteArray()
    }
}
