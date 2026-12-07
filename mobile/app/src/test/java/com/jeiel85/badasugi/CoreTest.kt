package com.jeiel85.badasugi

import com.jeiel85.badasugi.engine.LocalWhisperEngine
import com.jeiel85.badasugi.engine.Pcm
import com.jeiel85.badasugi.engine.PcmChunks
import com.jeiel85.badasugi.engine.Resampler
import com.jeiel85.badasugi.engine.SAMPLE_RATE
import com.jeiel85.badasugi.engine.Wav
import com.jeiel85.badasugi.link.HostOrder
import com.jeiel85.badasugi.link.PairPayload
import com.jeiel85.badasugi.link.PcJson
import com.jeiel85.badasugi.link.PinnedTls
import com.jeiel85.badasugi.link.UploadState
import com.jeiel85.badasugi.work.UploadWorker
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64

class PairPayloadTest {
    private val fp = "ab".repeat(32)

    private fun encoded(json: JSONObject) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(json.toString().toByteArray(Charsets.UTF_8))

    private fun sample() = JSONObject()
        .put("v", 1).put("id", "a1b2c3d4e5f60718").put("n", "회의실-PC")
        .put("h", JSONArray(listOf("192.168.0.10", "100.64.1.2"))).put("p", 47821)
        .put("fp", fp).put("c", "Zm9vYmFyYmF6cXV4MTIzNA")

    @Test
    fun webLinkWithFragment() {
        val p = PairPayload.fromLink("https://jeiel85.github.io/badasugi/pair.html#${encoded(sample())}")!!
        assertEquals("회의실-PC", p.pcName)
        assertEquals(listOf("192.168.0.10", "100.64.1.2"), p.hosts)
        assertEquals(47821, p.port)
        assertEquals(fp, p.fingerprint)
        assertEquals("a1b2c3d4e5f60718", p.pcId)
    }

    @Test
    fun appSchemeFragmentAndQuery() {
        val d = encoded(sample())
        assertEquals(47821, PairPayload.fromLink("badasugi://pair#$d")!!.port)
        assertEquals(47821, PairPayload.fromLink("badasugi://pair?d=$d")!!.port)
    }

    @Test
    fun fingerprintWithColonsAndUppercaseIsNormalized() {
        val colon = fp.uppercase().chunked(2).joinToString(":")
        val p = PairPayload.fromLink("badasugi://pair#${encoded(sample().put("fp", colon))}")!!
        assertEquals(fp, p.fingerprint)
    }

    @Test
    fun rejectsForeignOrBroken() {
        val d = encoded(sample())
        assertNull(PairPayload.fromLink("https://evil.example/badasugi/pair.html#$d"))
        assertNull(PairPayload.fromLink("https://jeiel85.github.io/other.html#$d"))
        assertNull(PairPayload.fromLink("badasugi://pair#not-base64-json"))
        assertNull(PairPayload.fromLink("badasugi://pair"))
        assertNull(PairPayload.fromLink("badasugi://pair#${encoded(sample().put("h", JSONArray()))}"))
        assertNull(PairPayload.fromLink("badasugi://pair#${encoded(sample().put("fp", "1234"))}"))
        assertNull(PairPayload.fromLink("badasugi://pair#${encoded(sample().put("p", 70000))}"))
        assertNull(PairPayload.fromLink("badasugi://pair#${encoded(sample().put("c", ""))}"))
    }
}

class PinnedTlsTest {
    private val der = "인증서 바이트".toByteArray()

    @Test
    fun matchesOnlySameDigest() {
        val hex = PinnedTls.sha256Hex(der)
        assertEquals(64, hex.length)
        assertTrue(PinnedTls.matches(der, hex))
        assertTrue(PinnedTls.matches(der, hex.uppercase().chunked(2).joinToString(":")))
        assertFalse(PinnedTls.matches(der, hex.replaceRange(0, 1, if (hex[0] == 'a') "b" else "a")))
        assertFalse(PinnedTls.matches("다른 인증서".toByteArray(), hex))
        assertFalse(PinnedTls.matches(der, ""))
    }

    @Test
    fun knownDigest() {
        // echo -n abc | sha256sum
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PinnedTls.sha256Hex("abc".toByteArray()))
    }
}

class HostOrderTest {
    @Test
    fun lastWorkingFirstThenSameSubnet() {
        val hosts = listOf("100.64.1.2", "10.0.0.5", "192.168.0.10")
        assertEquals(listOf("192.168.0.10", "100.64.1.2", "10.0.0.5"), HostOrder.order(hosts, listOf("192.168.0.33"), null))
        assertEquals(listOf("100.64.1.2", "192.168.0.10", "10.0.0.5"), HostOrder.order(hosts, listOf("192.168.0.33"), "100.64.1.2"))
        assertEquals(hosts, HostOrder.order(hosts, emptyList(), "1.2.3.4"))
    }
}

class PcJsonTest {
    @Test
    fun uploadStates() {
        val body = """[
            {"id":"20261205-101500-aabbcc","name":"회의.m4a","state":"working","pct":42},
            {"id":"b","name":"b.m4a","state":"done","sessionId":"s-1","at":"2026-12-05 10:20"},
            {"id":"c","name":"c.m4a","state":"empty"},
            {"id":"d","name":"d.m4a","state":"something-new"},
            {"name":"no id"}
        ]"""
        val jobs = PcJson.uploads(body)
        assertEquals(4, jobs.size)
        assertEquals(UploadState.WORKING, jobs[0].state)
        assertEquals(42, jobs[0].pct)
        assertEquals(UploadState.DONE, jobs[1].state)
        assertEquals("s-1", jobs[1].sessionId)
        assertTrue(jobs[1].state.finished)
        assertTrue(jobs[2].state.finished)
        assertEquals(UploadState.UNKNOWN, jobs[3].state)
        assertFalse(jobs[3].state.finished)
        assertNull(jobs[2].pct)
    }

    @Test
    fun stateParsingIgnoresCase() {
        assertEquals(UploadState.QUEUED, UploadState.parse("Queued"))
        assertEquals(UploadState.SUMMARIZING, UploadState.parse("summarizing"))
        assertEquals(false, UploadState.SUMMARIZING.finished)
        assertEquals(UploadState.RETRY, UploadState.parse(" retry "))
        assertEquals(UploadState.STOPPED, UploadState.parse("stopped"))
        assertEquals(UploadState.FAILED, UploadState.parse("failed"))
        assertEquals(UploadState.UNKNOWN, UploadState.parse(null))
    }

    @Test
    fun sessionAndError() {
        val s = PcJson.session(
            """{"id":"s1","title":"주간 회의","startedAt":"2026-12-05 10:00","durationMs":61000,"engine":"whisper","sourceFile":null,
               "summary":null,"lines":[{"startMs":0,"endMs":1500,"speaker":"화자 1","speakerNo":0,"text":"안녕하세요"},
               {"startMs":1500,"endMs":3000,"speaker":"","speakerNo":null,"text":"네"}]}""",
        )
        assertEquals(2, s.lines.size)
        assertNull(s.summary)
        assertEquals("화자 1", s.lines[0].speaker)
        assertNull(s.lines[1].speaker)
        assertNull(s.lines[1].speakerNo)
        assertEquals("pc", s.toTranscript().source)
        assertEquals("QR 이 지났어요", PcJson.error("""{"error":"QR 이 지났어요"}"""))
        assertNull(PcJson.error("<html>"))
    }
}

class AppVersionTest {
    @Test
    fun codes() {
        assertEquals(500, AppVersion.codeOf("0.5.0"))
        assertEquals(501, AppVersion.codeOf("v0.5.1"))
        assertEquals(10203, AppVersion.codeOf("1.2.3-beta"))
        assertEquals(129999, AppVersion.codeOf("12.99.99"))
        assertNull(AppVersion.codeOf("1.2"))
        assertNull(AppVersion.codeOf("1.100.0"))
        assertNull(AppVersion.codeOf("a.b.c"))
        assertTrue(AppVersion.codeOf("0.10.0")!! > AppVersion.codeOf("0.9.9")!!)
    }
}

class AudioTest {
    private fun pcmStream(samples: ShortArray): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        Pcm.writeLe(out, samples)
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test
    fun chunksCoverEverySampleOnceAndRespectMax() {
        val total = SAMPLE_RATE * 75 + 123
        val samples = ShortArray(total) { i -> ((i * 37) % 2000 - 1000).toShort() }
        val chunks = PcmChunks(pcmStream(samples), maxSamples = SAMPLE_RATE * 30).asSequence().toList()
        assertEquals(total, chunks.sumOf { it.size })
        assertTrue(chunks.all { it.size <= SAMPLE_RATE * 30 })
        assertEquals(3, chunks.size)
        // 이어 붙이면 원래와 같다
        val joined = chunks.flatMap { it.toList() }
        assertEquals(samples.toList(), joined)
    }

    @Test
    fun splitsAtQuietSpot() {
        val max = SAMPLE_RATE * 30
        val quietAt = max - SAMPLE_RATE // 끝에서 1초 앞
        val samples = ShortArray(max + 5000) { i -> if (i in quietAt until quietAt + 640) 0 else 8000 }
        val first = PcmChunks(pcmStream(samples), maxSamples = max).next()
        assertTrue("cut=${first.size}", first.size in quietAt..quietAt + 640)
    }

    @Test
    fun shortInputIsOneChunk() {
        val chunks = PcmChunks(pcmStream(ShortArray(1000) { 5 }), maxSamples = SAMPLE_RATE * 30).asSequence().toList()
        assertEquals(1, chunks.size)
        assertEquals(1000, chunks[0].size)
    }

    @Test
    fun resamplesStereo48kTo16kMono() {
        val r = Resampler(48_000, 2)
        var out = 0
        var allEqual = true
        repeat(10) {
            val buf = ShortArray(4800 * 2) { i -> if (i % 2 == 0) 1000 else 3000 } // 평균 2000
            val res = r.process(buf)
            out += res.size
            allEqual = allEqual && res.all { it.toInt() == 2000 }
        }
        // 48000 프레임 → 약 16000
        assertTrue("out=$out", out in 15_990..16_000)
        assertTrue(allEqual)
    }

    @Test
    fun wavHeader() {
        val h = Wav.header(32000)
        assertEquals("RIFF", String(h, 0, 4))
        assertEquals("WAVE", String(h, 8, 4))
        assertEquals("data", String(h, 36, 4))
        fun le32(at: Int) = (h[at].toInt() and 0xff) or (h[at + 1].toInt() and 0xff shl 8) or (h[at + 2].toInt() and 0xff shl 16) or (h[at + 3].toInt() and 0xff shl 24)
        assertEquals(36 + 32000, le32(4))
        assertEquals(16000, le32(24))
        assertEquals(32000, le32(28))
        assertEquals(32000, le32(40))
        assertEquals(44 + 4, Wav.bytes(shortArrayOf(1, 2)).size)
    }

    @Test
    fun noiseMarkersAreDropped() {
        assertTrue(LocalWhisperEngine.isNoise("[음악]"))
        assertTrue(LocalWhisperEngine.isNoise(" (박수) "))
        assertFalse(LocalWhisperEngine.isNoise("안녕하세요 (웃음) 반가워요"))
    }
}

class UploadNameTest {
    @Test
    fun safeNames() {
        // v0.6: 시각의 ":" 는 빼지 않고 "∶" 로 — 이름이 PC 기록의 제목이 된다 (빼면 "오후 300 녹음")
        assertEquals("12월 5일 오후 3∶00 녹음.m4a", UploadWorker.uploadName("12월 5일 오후 3:00 녹음"))
        assertEquals("evil.m4a", UploadWorker.uploadName("../evil"))
        assertEquals("녹음.m4a", UploadWorker.uploadName("   "))
    }
}
