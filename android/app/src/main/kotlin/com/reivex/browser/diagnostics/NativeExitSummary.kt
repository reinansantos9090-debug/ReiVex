package com.reivex.browser.diagnostics

import java.io.IOException
import java.io.InputStream

/**
 * Reads only the necessary fields of AOSP debuggerd/proto/tombstone.proto.
 * Never returns the raw abort message, paths, memory, log buffers, or thread names.
 */
internal object NativeExitSummary {
    private const val MAX_TRACE_BYTES = 2 * 1024 * 1024
    private const val MAX_FRAMES = 12
    private val buildIdFormat = Regex("[0-9a-fA-F]{8,64}")
    private val knownModules = setOf(
        "libwebviewchromium.so", "libmonochrome.so", "libmonochrome_64.so",
        "libart.so", "libc.so", "libbase.so", "libutils.so", "libandroid_runtime.so",
        "libgui.so", "libhwui.so", "libandroid.so",
    )

    fun summarize(input: InputStream): List<String> {
        val raw = ByteArray(MAX_TRACE_BYTES)
        var size = 0
        try {
            while (size < raw.size) {
                val read = input.read(raw, size, minOf(8192, raw.size - size))
                if (read <= 0) break
                size += read
            }
        } catch (_: IOException) {
            // A bounded, complete prefix can still hold the abort reason and failing thread.
        }
        var pid = 0L
        var tid = 0L
        var reason: String? = null
        val trace = Wire(raw, 0, size)
        trace.fields { number, scalar, nested ->
            when (number) {
                5 -> pid = scalar
                6 -> tid = scalar
                14 -> reason = nested?.text(4096)?.let(::classify)
            }
        }
        val frames = mutableListOf<String>()
        if (tid > 0) trace.fields { number, _, threadEntry ->
            if (number != 16 || threadEntry == null || frames.size >= MAX_FRAMES) return@fields
            var key = 0L
            var thread: Wire? = null
            threadEntry.fields { field, scalar, nested ->
                when (field) {
                    1 -> key = scalar
                    2 -> thread = nested
                }
            }
            if (key == tid) thread?.fields { field, _, frame ->
                if (field == 4 && frame != null && frames.size < MAX_FRAMES) summarizeFrame(frame)?.let(frames::add)
            }
        }
        return buildList {
            reason?.let { add("falha_nativa=$it") }
            if (pid > 0 && tid > 0) add("thread_falha=" + if (pid == tid) "principal" else "secundaria")
            addAll(frames)
        }
    }

    private fun classify(message: String): String? = when {
        "invalid weak global reference" in message && "NewGlobalRef" in message -> "jni_referencia_fraca_invalida_NewGlobalRef"
        "JNI DETECTED ERROR" in message -> "jni_abort"
        "Unexpected instruction: unused-e3" in message -> "art_instrucao_reservada_e3"
        "Unexpected instruction:" in message -> "art_instrucao_inesperada"
        else -> null
    }

    private fun summarizeFrame(wire: Wire): String? {
        var relPc = 0L
        var module: String? = null
        var buildId: String? = null
        wire.fields { field, scalar, nested ->
            when (field) {
                1 -> relPc = scalar
                6 -> module = nested?.text(1024)?.substringAfterLast('/')?.substringAfterLast('!')?.takeIf(knownModules::contains)
                8 -> buildId = nested?.text(64)?.takeIf(buildIdFormat::matches)
            }
        }
        val name = module ?: return null
        // An omitted proto3 zero offset is valid. Larger values are not needed for this allowlist.
        if (relPc < 0 || relPc > 0xffffffffL) return null
        return "quadro_nativo=$name+0x${relPc.toString(16)}" + (buildId?.let { " build_id=$it" } ?: "")
    }

    private class Wire(private val bytes: ByteArray, private val start: Int, private val end: Int) {
        fun text(max: Int): String? =
            if (end - start <= max) bytes.decodeToString(start, end) else null

        fun fields(visitor: (Int, Long, Wire?) -> Unit) {
            var cursor = start
            fun varint(): Long? {
                var value = 0L
                for (index in 0..9) {
                    if (cursor >= end) return null
                    val b = bytes[cursor++].toInt() and 255
                    if (index == 9 && b > 1) return null
                    value = value or ((b and 127).toLong() shl (index * 7))
                    if (b < 128) return value
                }
                return null
            }

            while (cursor < end) {
                val tag = varint()?.takeIf { it in 8..0xffffffffL } ?: return
                val number = (tag ushr 3).toInt()
                when ((tag and 7L).toInt()) {
                    0 -> visitor(number, varint() ?: return, null)
                    1 -> { if (end - cursor < 8) return; cursor += 8 }
                    2 -> {
                        val len = varint()?.takeIf { it >= 0 && it <= end - cursor }?.toInt() ?: return
                        visitor(number, -1, Wire(bytes, cursor, cursor + len))
                        cursor += len
                    }
                    5 -> { if (end - cursor < 4) return; cursor += 4 }
                    else -> return // Unsupported or malformed wire type.
                }
            }
        }
    }
}
