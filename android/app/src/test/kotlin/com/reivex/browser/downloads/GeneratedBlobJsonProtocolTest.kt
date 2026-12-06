package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GeneratedBlobJsonProtocolTest {
    private val token = "0123456789abcdef0123456789abcdef"

    @Test fun nativeParserAcceptsOnlyExactControlSchemaAndSize() {
        val good = """{"type":"start","token":"$token","href":"blob:https://example.test/document","contentType":"text/plain","size":12}"""
        val start = GeneratedBlobProtocol.control(good) as GeneratedBlobProtocol.Event.Start
        assertEquals(token, start.token)
        assertEquals(12, start.size)
        assertEquals("text/plain", start.mime)
        assertEquals("blob:https://example.test/document", start.href)
        assertTrue(GeneratedBlobProtocol.control("""{"type":"finish","token":"$token"}""")
            is GeneratedBlobProtocol.Event.Finish)
        assertTrue(GeneratedBlobProtocol.control("""{"type":"abort","token":"$token"}""")
            is GeneratedBlobProtocol.Event.Abort)
        for (bad in listOf(
            good.replace("\"size\":12", "\"size\":0"), good.replace("\"size\":12", "\"size\":\"12\""),
            good.replace("\"size\":12", "\"size\":1.2"), good.replace("\"size\":12", "\"size\":0x12"),
            good.replace("\"size\":12", "\"size\":12,\"size\":13"), good.replace("\"size\"", "size"),
            good.replace("\"size\":12", "\"size\":12,\"extra\":null"),
            good.replace("\"size\":12", "\"size\":[12]"), good.replace("\"size\":12", "\"size\":4194305"),
            good.replace("document", "X".repeat(1_024)), good + "{}",
            """{"type":"open","token":"$token"}""", """{"type":"finish","token":"$token","href":"test"}""",
        )) assertNull(bad.take(100), GeneratedBlobProtocol.control(bad))
    }

    @Test fun boundsManifestBeforeAndroidParsingAndRejectsAmbiguousFields() {
        val row = """{"id":1,"href":"blob:https://example.test/document","label":"Arquivo \u00e9","suggestedName":null}"""
        val good = """{"offers":[$row]}"""
        val found = checkNotNull(GeneratedBlobProtocol.offers(good)).single()
        assertEquals(1, found.id)
        assertEquals("Arquivo é", found.label)
        assertNull(found.suggestedName)
        for (bad in listOf(
            "null", """{"offers":[]}""", """{"offers":[[$row]]}""",
            """{"offers":[${List(33) { row }.joinToString(",")}]}""",
            good.replace("\"id\":1", "\"id\":1,\"id\":2"), good.replace("\"id\":1", "\"id\":1.0"),
            good.replace("null", "'arquivo'"), good.replace("null", "\"\\x2e\""),
            good.replace("Arquivo", "X".repeat(161)),
            good.replace("Arquivo", "X".repeat(GeneratedBlobDownloadPolicy.MAX_MANIFEST_CHARS)),
            """{"offers":[$row],"instructions":"anything"}""",
        )) assertNull(bad.take(100), GeneratedBlobProtocol.offers(bad))
    }
}
