package com.jeiel85.badasugi.engine

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/**
 * m4a 등 녹음 파일 → 16 kHz mono 16-bit raw PCM 파일. 메모리에 다 올리지 않고 흘려 쓴다.
 * 돌려주는 값은 쓴 표본 수.
 */
object AudioDecoder {
    fun decodeToPcm(input: File, output: File, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): Long {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var written = 0L
        try {
            extractor.setDataSource(input.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("소리가 든 파일이 아니에요")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

            val c = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }
            codec = c
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            var resampler = Resampler(rate, channels)

            BufferedOutputStream(output.outputStream(), 256 * 1024).use { out ->
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var shorts = ShortArray(0)
                while (!outputDone) {
                    if (isCancelled()) throw InterruptedException()
                    if (!inputDone) {
                        val i = c.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = c.getInputBuffer(i)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                c.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    when (val o = c.dequeueOutputBuffer(info, 10_000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = c.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            resampler = Resampler(rate, channels)
                        }
                        else -> if (o >= 0) {
                            val buf = c.getOutputBuffer(o)!!
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            buf.order(ByteOrder.LITTLE_ENDIAN)
                            val count: Int
                            if (floatPcm) {
                                val fb = buf.asFloatBuffer()
                                count = fb.remaining()
                                if (shorts.size < count) shorts = ShortArray(count)
                                for (k in 0 until count) shorts[k] = (fb.get(k).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                            } else {
                                val sb = buf.asShortBuffer()
                                count = sb.remaining()
                                if (shorts.size < count) shorts = ShortArray(count)
                                sb.get(shorts, 0, count)
                            }
                            if (count > 0) {
                                val res = resampler.process(shorts, count)
                                Pcm.writeLe(out, res)
                                written += res.size
                            }
                            if (durationUs > 0 && info.presentationTimeUs > 0) {
                                onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                            }
                            c.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
        onProgress(1f)
        return written
    }
}
