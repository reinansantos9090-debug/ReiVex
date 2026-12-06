package com.reivex.browser.downloads

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadIntegrityReportTest {
    @Test fun shaComparisonUsesTheActualDigestAndNormalizesTheReference() {
        val digest = ByteArrayInputStream("ReiVex".toByteArray()).use { calculateDownloadSha256(it) }
        val actual = output(DownloadIntegrityReport.sha256(digest, "  ${digest.uppercase()} \n"))
        assertTrue(actual.contains("Método: SHA-256\n"))
        assertTrue(actual.contains("Calculado: $digest\n"))
        assertTrue(actual.contains("Referência: $digest\n"))
        assertTrue(actual.contains("Resultado: Corresponde à referência informada\n"))
        assertTrue(actual.endsWith("Fim do relatório.\n"))
        assertFalse(actual.startsWith("\uFEFF"))
        val different = output(DownloadIntegrityReport.sha256(digest, "0".repeat(64)))
        assertTrue(different.contains("Resultado: Não corresponde à referência informada\n"))
    }

    @Test fun noReferenceDoesNotClaimVerificationAndInvalidInputsAreNotExported() {
        val hash = "a".repeat(64)
        val actual = output(DownloadIntegrityReport.sha256(hash, "  "))
        assertTrue(actual.contains("Referência: Não informada\n"))
        assertTrue(actual.contains("Resultado: Calculado sem comparação\n"))
        assertNull(DownloadIntegrityReport.sha256("!not-a-digest", hash))
        assertNull(DownloadIntegrityReport.sha256(hash, "https://host.local/segredo"))
        assertNull(DownloadIntegrityReport.sha256(hash, hash + "\nNova linha"))
    }

    @Test fun sfvUsesNumbersOnlyAndReportsComparisonVersusUnavailableReads() {
        val items = listOf(
            sfvRow(DownloadIntegritySfv.Status.MATCH, 0, 0),
            sfvRow(DownloadIntegritySfv.Status.MISMATCH, 1, 0xffff_ffffL),
            sfvRow(DownloadIntegritySfv.Status.MISSING, 2),
            sfvRow(DownloadIntegritySfv.Status.NOT_FILE, 3),
            sfvRow(DownloadIntegritySfv.Status.FILE_TOO_LARGE, 4),
            sfvRow(DownloadIntegritySfv.Status.READ_FAILED, 5),
        )
        val rendered = output(DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(items)))
        assertTrue(rendered.contains("Total: 6 | Correspondem: 1 | Diferentes: 1 | Não comparados: 4\n"))
        assertTrue(rendered.contains("Item 1: CRC32 corresponde | Referência: 00000000 | Calculado: 00000000\n"))
        assertTrue(rendered.contains("Item 2: CRC32 diferente | Referência: 00000001 | Calculado: ffffffff\n"))
        assertTrue(rendered.contains("Item 3: Arquivo ausente nesta pasta | Referência: 00000002 | Calculado: Não calculado\n"))
        assertTrue(rendered.contains("Item 4: O caminho não aponta para um arquivo"))
        assertTrue(rendered.contains("Item 5: Arquivo excede o limite de leitura"))
        assertTrue(rendered.contains("Item 6: Não foi possível ler o arquivo"))
        assertTrue(rendered.contains(DownloadIntegritySfvPresentation.NOTICE))
        assertFalse(rendered.contains("pasta-privada"))
        assertFalse(rendered.contains("nome-sensível.ext"))
    }

    @Test fun incompleteOrInconsistentSfvMeasurementsAreNotExported() {
        val valid = sfvRow(DownloadIntegritySfv.Status.MATCH, 1, 1)
        assertNull(DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(emptyList())))
        assertNull(DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(listOf(valid), DownloadIntegritySfv.Error.READ_FAILED)))
        assertNull(DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(listOf(valid.copy(actualCrc32 = null)))))
        assertNull(DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(listOf(valid.copy(actualCrc32 = 2)))))
        assertNull(DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(listOf(valid.copy(actualCrc32 = 1L shl 32)))))
        assertNull(DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(List(DownloadIntegritySfv.MAX_ENTRIES + 1) { valid })))
    }

    @Test fun sfvRowsAreSnapshottedWithoutDependingOnTheOriginalList() {
        val source = mutableListOf(sfvRow(DownloadIntegritySfv.Status.MATCH, 0, 0))
        val report = DownloadIntegrityReport.sfv(DownloadIntegritySfv.Verification(source))
        source.clear()
        val rendered = output(report)
        assertTrue(rendered.contains("Total: 1"))
        assertTrue(rendered.contains("Item 1: CRC32 corresponde"))
    }

    @Test fun openingWritingAndClosingFailuresAreReportedByTheSaveOperation() {
        val report = checkNotNull(DownloadIntegrityReport.sha256("a".repeat(64), ""))
        assertThrows(IOException::class.java) { report.save { throw IOException("provider unavailable") } }
        var closedAfterFailure = false
        assertThrows(IOException::class.java) {
            report.save {
                object : OutputStream() {
                    override fun write(b: Int) { throw IOException("disk full") }
                    override fun close() { closedAfterFailure = true }
                }
            }
        }
        assertTrue(closedAfterFailure)
        assertThrows(IOException::class.java) {
            report.save {
                object : ByteArrayOutputStream() {
                    override fun close() { throw IOException("commit rejected") }
                }
            }
        }
    }

    private fun sfvRow(status: DownloadIntegritySfv.Status, reference: Long, actual: Long? = null) =
        DownloadIntegritySfv.ItemResult(
            DownloadIntegritySfv.Entry("pasta-privada/nome-sensível.ext", reference),
            status,
            actual,
        )

    private fun output(report: DownloadIntegrityReport?): String {
        val stream = ByteArrayOutputStream()
        checkNotNull(report).save { stream }
        return String(stream.toByteArray(), Charsets.UTF_8)
    }
}
