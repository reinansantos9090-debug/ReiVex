package com.reivex.browser.downloads

import java.io.OutputStream
import java.io.Writer

/** Only verified results and explicit status labels may enter this local, path-free export. */
internal sealed class DownloadIntegrityReport {
    abstract val suggestedFileName: String

    /** Own the destination stream, and propagate a failed write or close to the caller. */
    fun save(openDestination: () -> OutputStream) {
        openDestination().bufferedWriter(Charsets.UTF_8).use(::writeTo)
    }

    private fun writeTo(writer: Writer) {
        // A failed document provider can leave a partial file. Only a full report has the footer.
        writer.line("ReiVex: relatório de integridade (v1)")
        writeBody(writer)
        writer.line("Fim do relatório.")
    }

    protected abstract fun writeBody(writer: Writer)

    private class Sha256(
        private val calculated: String,
        private val reference: String?,
    ) : DownloadIntegrityReport() {
        override val suggestedFileName = "ReiVex-integridade-sha256.txt"

        override fun writeBody(writer: Writer) {
            writer.line("Método: SHA-256")
            writer.line("Calculado: $calculated")
            writer.line("Referência: ${reference ?: "Não informada"}")
            val status = when (compareDownloadSha256(calculated, reference.orEmpty())) {
                DownloadIntegrityMatch.MATCH -> "Corresponde à referência informada"
                DownloadIntegrityMatch.MISMATCH -> "Não corresponde à referência informada"
                DownloadIntegrityMatch.NO_EXPECTED_HASH -> "Calculado sem comparação"
                DownloadIntegrityMatch.INVALID_EXPECTED_HASH -> error("The reference was not validated")
            }
            writer.line("Resultado: $status")
        }
    }

    private data class SfvRow(
        val status: DownloadIntegritySfv.Status,
        val reference: Long,
        val calculated: Long?,
    )

    private class Sfv(private val rows: List<SfvRow>) : DownloadIntegrityReport() {
        override val suggestedFileName = "ReiVex-integridade-sfv.txt"

        override fun writeBody(writer: Writer) {
            val matched = rows.count { it.status == DownloadIntegritySfv.Status.MATCH }
            val different = rows.count { it.status == DownloadIntegritySfv.Status.MISMATCH }
            writer.line("Método: SFV / CRC32")
            writer.line(DownloadIntegritySfvPresentation.NOTICE)
            writer.line("Total: ${rows.size} | Correspondem: $matched | Diferentes: $different | Não comparados: ${rows.size - matched - different}")
            writer.line("Os números seguem a ordem da lista verificada. Nomes e caminhos foram omitidos.")
            rows.forEachIndexed { index, row ->
                val status = DownloadIntegritySfvPresentation.status(row.status)
                val calculated = row.calculated?.crcHex() ?: "Não calculado"
                writer.line("Item ${index + 1}: $status | Referência: ${row.reference.crcHex()} | Calculado: $calculated")
            }
        }
    }

    companion object {
        fun sha256(calculated: String, expected: String): DownloadIntegrityReport? {
            val digest = normalizeExpectedSha256(calculated) ?: return null
            val reference = if (expected.isBlank()) null else normalizeExpectedSha256(expected) ?: return null
            return Sha256(digest, reference)
        }

        fun sfv(verification: DownloadIntegritySfv.Verification): DownloadIntegrityReport? {
            if (verification.error != null || verification.entries.size !in 1..DownloadIntegritySfv.MAX_ENTRIES) return null
            // Do not copy paths into the export object, even while the chooser is open.
            return Sfv(verification.entries.map { item ->
                val compared = item.status == DownloadIntegritySfv.Status.MATCH || item.status == DownloadIntegritySfv.Status.MISMATCH
                val expected = item.entry.crc32
                val actual = item.actualCrc32
                if (expected !in 0..0xffff_ffffL || compared != (actual != null) ||
                    (actual != null && (actual !in 0..0xffff_ffffL || DownloadIntegritySfv.compare(item.entry, actual) != item.status))
                ) return null
                SfvRow(item.status, expected, actual)
            })
        }
    }
}

private fun Long.crcHex() = toString(16).padStart(8, '0')

private fun Writer.line(value: String) {
    write(value)
    write("\n")
}
