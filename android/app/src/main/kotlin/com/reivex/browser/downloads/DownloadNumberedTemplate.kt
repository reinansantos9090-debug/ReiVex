package com.reivex.browser.downloads

import java.net.URI

internal sealed interface NumberedDownloadResult {
    class Ready(val text: String, val review: DownloadBatchReview) : NumberedDownloadResult
    data class Invalid(val message: String) : NumberedDownloadResult
}

internal sealed interface DownloadTemplatePreparation {
    data class Ready(val plan: DownloadTemplatePlan) : DownloadTemplatePreparation
    data class Invalid(val message: String) : DownloadTemplatePreparation
}

/** URLs are produced by index, not retained. The model is only an in-memory review draft. */
internal class DownloadTemplatePlan(
    val count: Long,
    val host: String,
    private val urlAtIndex: (Long) -> String,
) {
    fun urlAt(index: Long): String {
        require(index in 0 until count)
        return urlAtIndex(index)
    }
}

internal data class DownloadTemplateRange(
    val start: String = "1",
    val end: String = "",
    val step: String = "1",
    val padding: String = "",
)

/** Offline generation only: no access to DownloadStore, networking or the scheduler. */
internal object DownloadNumberedTemplate {
    private val placeholder = Regex("""\{(n(?:[1-8])?)\}""")
    private const val MARKER = "reivexnumberedmarker"
    const val MAX_TEMPLATE_CHARS = 2048

    /** One range per key, in the order the keys first appear in the URL. */
    fun markers(raw: String): List<String> =
        placeholder.findAll(raw.take(MAX_TEMPLATE_CHARS)).map { it.groupValues[1] }.distinct().toList()

    /** Preserve the single-marker call and existing {n} template syntax. */
    fun generate(raw: String, start: String, end: String, step: String, padding: String): NumberedDownloadResult =
        generate(raw, mapOf("n" to DownloadTemplateRange(start, end, step, padding)))

    fun generate(raw: String, ranges: Map<String, DownloadTemplateRange>): NumberedDownloadResult {
        val model = when (val result = prepare(raw, ranges)) {
            is DownloadTemplatePreparation.Invalid -> return NumberedDownloadResult.Invalid(result.message)
            is DownloadTemplatePreparation.Ready -> result.plan
        }
        return previewAsManualBatch(model)
            ?: NumberedDownloadResult.Invalid("O lote não cabe na revisão de texto. Use a revisão em páginas.")
    }

    /** Preserve the older small-list review when it fits, without bounding the actual model. */
    fun previewAsManualBatch(model: DownloadTemplatePlan): NumberedDownloadResult.Ready? {
        if (model.count > DOWNLOAD_BATCH_MAX_LINKS) return null
        val links = StringBuilder()
        repeat(model.count.toInt()) { row ->
            val link = model.urlAt(row.toLong())
            val separator = if (row > 0) 1 else 0
            if (links.length + link.length + separator > DOWNLOAD_BATCH_MAX_TEXT) return null
            if (row > 0) links.append('\n')
            links.append(link)
        }
        val text = links.toString()
        val review = reviewDownloadBatch(text)
        return NumberedDownloadResult.Ready(text, review).takeIf { !review.overLimit }
    }

    fun prepare(raw: String, ranges: Map<String, DownloadTemplateRange>): DownloadTemplatePreparation {
        val template = raw.trim()
        val badTemplate = DownloadTemplatePreparation.Invalid(
            "Use {n} ou {n1} a {n8} no caminho de um endereço HTTPS, sem usuário, senha, parâmetros ou fragmento.",
        )
        if (template.length !in 1..MAX_TEMPLATE_CHARS || template.any { it.isWhitespace() || it.isISOControl() } ||
            template.contains(MARKER, ignoreCase = true)) return badTemplate

        val matches = placeholder.findAll(template).toList()
        val keys = matches.map { it.groupValues[1] }.distinct()
        if (keys.isEmpty() || matches.count { it.groupValues[1] == "n" } > 1) return badTemplate
        val reference = runCatching { URI(placeholder.replace(template, MARKER)) }.getOrNull()
        if (reference == null || !reference.scheme.equals("https", true) || reference.host.isNullOrBlank() ||
            reference.rawUserInfo != null || reference.rawQuery != null || reference.rawFragment != null ||
            reference.port != -1 && reference.port !in 1..65535 ||
            reference.rawPath?.windowedMarkerCount() != matches.size
        ) return badTemplate
        if (ranges.keys != keys.toSet()) return DownloadTemplatePreparation.Invalid("Preencha o intervalo de cada marcador.")

        val sequences = keys.associateWith { key ->
            parseRange(ranges.getValue(key)) ?: return DownloadTemplatePreparation.Invalid(
                "Revise {$key}: informe números de até 9 dígitos ou letras de A a Z do mesmo tipo (maiúsculas " +
                    "ou minúsculas), em ordem crescente e com passo positivo. Zeros à esquerda só valem para números.",
            )
        }
        var count = 1L
        for (sequence in sequences.values) {
            if (sequence.count > Long.MAX_VALUE / count)
                return DownloadTemplatePreparation.Invalid(
                    "O número de combinações excede o que o gerenciador consegue contar. Reduza os intervalos.",
                )
            count *= sequence.count
        }

        val indexByKey = keys.mapIndexed { index, key -> key to index }.toMap()
        val dimensions = keys.map(sequences::getValue)
        return DownloadTemplatePreparation.Ready(DownloadTemplatePlan(count, reference.host) { row ->
            // Mixed-radix indexing permits a jump to any page without traversing prior links.
            var rest = row
            val values = Array(dimensions.size) { "" }
            for (i in dimensions.indices.reversed()) {
                val sequence = dimensions[i]
                values[i] = sequence.value(rest % sequence.count)
                rest /= sequence.count
            }
            placeholder.replace(template) { values[indexByKey.getValue(it.groupValues[1])] }
        })
    }

    private fun String.windowedMarkerCount(): Int {
        var count = 0
        var next = indexOf(MARKER)
        while (next >= 0) {
            count++
            next = indexOf(MARKER, next + MARKER.length)
        }
        return count
    }

    private fun number(value: String): Long? =
        value.takeIf { it.length in 1..9 && it.all { c -> c in '0'..'9' } }?.toLongOrNull()

    private fun parseRange(input: DownloadTemplateRange): Sequence? {
        val stride = number(input.step)?.takeIf { it > 0 } ?: return null
        val width = if (input.padding.isEmpty()) 0 else number(input.padding)?.takeIf { it in 0..9 }?.toInt()
            ?: return null
        val first = number(input.start)
        val last = number(input.end)
        if (first != null && last != null && first <= last) return Sequence(first, last, stride, width, false)

        val firstLetter = input.start.singleOrNull() ?: return null
        val lastLetter = input.end.singleOrNull() ?: return null
        val sameCase = (firstLetter in 'A'..'Z' && lastLetter in 'A'..'Z') ||
            (firstLetter in 'a'..'z' && lastLetter in 'a'..'z')
        if (!sameCase || firstLetter > lastLetter || width != 0) return null
        return Sequence(firstLetter.code.toLong(), lastLetter.code.toLong(), stride, 0, true)
    }

    private data class Sequence(val start: Long, val end: Long, val stride: Long, val width: Int, val letters: Boolean) {
        val count: Long get() = (end - start) / stride + 1
        fun value(index: Long): String {
            val value = start + index * stride
            return if (letters) value.toInt().toChar().toString() else value.toString().padStart(width, '0')
        }
    }
}
