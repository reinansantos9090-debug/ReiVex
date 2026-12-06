package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class DownloadQueueTemplateTest {
    @Test fun roundTripsOnlyConfiguration() {
        val basic = DownloadQueueTemplate(0, false, 0, null)
        val scheduled = DownloadQueueTemplate(4, true, 2048, DownloadQueueWindow(65, 1380, 90))
        for (template in listOf(basic, scheduled)) {
            val data = DownloadQueueTemplateCodec.encode(template)
            assertEquals(template, DownloadQueueTemplateCodec.decode(data.inputStream()))
            val keys = org.json.JSONObject(data.toString(Charsets.UTF_8)).keys().asSequence().toSet()
            val expected = setOf("format", "version", "parallelLimit", "highPriority", "rateKiB")
            assertEquals(if (template.window == null) expected else expected + "window", keys)
        }
    }

    @Test fun rejectsUnknownDuplicateCoercedMalformedAndOversizeData() {
        val prefix = """{"format":"reivex-queue-template","version":1,"parallelLimit":0,"highPriority":false,"rateKiB":0"""
        val invalid = listOf(
            """$prefix,"url":"literal"}""", """$prefix,"highPriority":true}""", "$prefix}{}",
            prefix.replace("\"version\":1", "\"version\":2") + "}",
            prefix.replace("\"highPriority\":false", "\"highPriority\":\"false\"") + "}",
            prefix.replace("\"parallelLimit\":0", "\"parallelLimit\":0.0") + "}",
            prefix.replace("\"rateKiB\":0", "\"rateKiB\":42") + "}",
            """$prefix,"window":{"days":1,"start":0,"end":0}}""",
            """$prefix,"window":{"days":1,"start":0,"end":720,"name":"literal"}}""",
            "$prefix}" + " ".repeat(4096),
        )
        invalid.forEach { entry ->
            assertThrows(Exception::class.java) { DownloadQueueTemplateCodec.decode(entry.byteInputStream()) }
        }
        assertThrows(Exception::class.java) {
            DownloadQueueTemplateCodec.decode(byteArrayOf(0xc3.toByte(), 0x28).inputStream())
        }
    }
}
