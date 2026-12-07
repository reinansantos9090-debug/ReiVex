package com.reivex.browser.diagnostics

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeExitSummaryTest {
    @Test fun onlyKnownFramesOfCrashingThreadAreReported() {
        val trace = scalar(5, 100) + scalar(6, 100) +
            field(14, "JNI DETECTED ERROR invalid weak global reference; in call to NewGlobalRef; Cookie=hidden".encodeToByteArray()) +
            thread(31, frame("libc.so", 21, "aabbccdd")) +
            thread(100, frame("/data/app/private/base.apk!libwebviewchromium.so", 257, "deadbeef19") +
                frame("/secret/account/path.so", 500, "aabbccdd") + frame("libart.so", 10, "cookie=test")) +
            field(18, "private_logs".encodeToByteArray())

        assertEquals(listOf(
            "falha_nativa=jni_referencia_fraca_invalida_NewGlobalRef",
            "thread_falha=principal",
            "quadro_nativo=libwebviewchromium.so+0x101 build_id=deadbeef19",
            "quadro_nativo=libart.so+0xa",
        ), NativeExitSummary.summarize(trace.inputStream()))
    }

    @Test fun recognizesArtSeparatelyAndIgnoresUntrustedText() {
        val trace = scalar(5, 200) + scalar(6, 201) +
            field(14, "Unexpected instruction: unused-e3; sensitive".encodeToByteArray())
        assertEquals(listOf("falha_nativa=art_instrucao_reservada_e3", "thread_falha=secundaria"),
            NativeExitSummary.summarize(trace.inputStream()))
        val unknown = field(14, "alice@example.com".encodeToByteArray())
        assertTrue(NativeExitSummary.summarize(unknown.inputStream()).isEmpty())
    }

    @Test fun malformedTailIsIgnoredWithoutLeaks() {
        val partialTrace = scalar(5, 2) + scalar(6, 2) +
            field(14, "JNI DETECTED ERROR secret".encodeToByteArray()) +
            byteArrayOf(0x72, 0xff.toByte(), 0xff.toByte())
        val result = NativeExitSummary.summarize(partialTrace.inputStream())
        assertEquals(listOf("falha_nativa=jni_abort", "thread_falha=principal"), result)
        assertFalse(result.joinToString().contains("secret"))
    }

    private fun frame(module: String, offset: Long, id: String): ByteArray = field(4,
        scalar(1, offset) + field(6, module.encodeToByteArray()) + field(8, id.encodeToByteArray()),
    )
    private fun thread(id: Long, frames: ByteArray) = field(16, scalar(1, id) + field(2, frames))
    private fun field(number: Int, data: ByteArray) =
        varint((number * 8 + 2).toLong()) + varint(data.size.toLong()) + data
    private fun scalar(number: Int, value: Long) = varint((number * 8).toLong()) + varint(value)
    private fun varint(value: Long): ByteArray = ByteArrayOutputStream().apply {
        var rest = value
        while (rest >= 128) {
            write((rest.toInt() and 127) or 128)
            rest = rest ushr 7
        }
        write(rest.toInt())
    }.toByteArray()
}
