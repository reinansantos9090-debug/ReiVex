package com.reivex.browser.filehub.webdav

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class WebDavBrowserTest {
    @Test
    fun onlyExplicitHttpsDirectoryIsAcceptedAndCanonicalized() {
        assertEquals(
            "https://dav.example/dav/team/",
            WebDavAddress.authorizedRoot("https://dav.example:443/dav/team")?.toString()
        )
        assertNull(WebDavAddress.authorizedRoot("http://dav.example/dav/"))
        assertNull(WebDavAddress.authorizedRoot("https://user:pass@dav.example/dav/"))
        assertNull(WebDavAddress.authorizedRoot("https://dav.example/dav/?token=x"))
    }

    @Test
    fun exactOriginAndAuthorizedDirectoryConstrainResolvedPaths() {
        val root = "https://dav.example/dav/team/".toHttpUrl()
        assertNotNull(WebDavAddress.resolveHref(root, "folder/report.pdf", root))
        assertNull(WebDavAddress.resolveHref(root, "../outside.txt", root))
        assertNull(WebDavAddress.resolveHref(root, "https://other.example/dav/team/file", root))
        assertNull(WebDavAddress.resolveHref(root, "https://dav.example:444/dav/team/file", root))
        assertNull(WebDavAddress.resolveHref(root, "%2e%2e/outside.txt", root))
        assertFalse(WebDavAddress.isWithin("https://dav.example/dav/teams/".toHttpUrl(), root))
        assertFalse(WebDavAddress.isDirectChild(
            "https://dav.example/dav/team/folder/child.txt".toHttpUrl(),
            "https://dav.example/dav/team/".toHttpUrl()
        ))
    }

    @Test
    fun parentNavigationCannotEscapeTheAuthorizedRoot() {
        val session = WebDavBrowserSession("https://dav.example/dav/team/")
        val root = session.root
        assertNull(session.parent(root))
        val child = WebDavDirectory(
            root.sessionToken,
            "https://dav.example/dav/team/folder/".toHttpUrl()
        )
        assertEquals(root.address, session.parent(child)?.address)
        session.close()
    }

    @Test
    fun parsesImmediateChildrenAndIgnoresTheSelfResponse() {
        val root = "https://dav.example/dav/team/".toHttpUrl()
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/team/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/team/folder/</d:href>
                <d:propstat><d:prop><d:displayname>folder</d:displayname>
                  <d:resourcetype><d:collection/></d:resourcetype></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/team/report.pdf</d:href>
                <d:propstat><d:prop><d:displayname>report.pdf</d:displayname>
                  <d:getcontentlength>4096</d:getcontentlength></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent().toByteArray()
        val result = WebDavXml.parse(xml, root, root, Any()) as WebDavListing.Success
        assertEquals(2, result.entries.size)
        assertTrue(result.entries.first { it.displayName == "folder" }.isCollection)
        assertEquals(4096L, result.entries.first { it.displayName == "report.pdf" }.sizeBytes)
    }

    @Test
    fun rejectsDoctypeAndExternalEntityPayloads() {
        val root = "https://dav.example/dav/team/".toHttpUrl()
        val xml = """<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
            <d:multistatus xmlns:d="DAV:"><d:response><d:href>&e;</d:href></d:response></d:multistatus>
        """.trimIndent().toByteArray()
        assertNull(WebDavXml.parse(xml, root, root, Any()))
    }

    @Test
    fun credentialsAreEncodedForBasicAuthAndRedacted() {
        val credentials = WebDavCredentials("alice", "p@ss")
        assertEquals("Basic YWxpY2U6cEBzcw==", credentials.authorizationValue())
        assertFalse(credentials.toString().contains("p@ss"))
    }

    @Test
    fun queueHandoffIsSingleUseWithinSelectedDirectoryAndScope() {
        val rootUrl = "https://dav.example/dav/team/"
        WebDavBrowserSession(rootUrl, WebDavCredentials("demo", "test")).use { session ->
            WebDavBrowserSession(rootUrl).use { another ->
                fun file(path: String) = WebDavEntry(session.root.sessionToken,
                    (rootUrl + path).toHttpUrl(), path, false, 123, null)
                val first = session.reviewForDownload(file("first.txt"))!!
                assertNull(another.consumeForQueue(first))
                val authorized = session.consumeForQueue(first)!!
                assertEquals("Basic ZGVtbzp0ZXN0", authorized.headers["Authorization"])
                assertFalse(authorized.toString().contains("ZGVtbzp0ZXN0"))
                assertNull(session.consumeForQueue(first))
                assertEquals(authorized.scope,
                    session.consumeForQueue(session.reviewForDownload(file("second.txt"))!!)?.scope)
                assertNull(session.reviewForDownload(file("../outside")))
            }
        }
    }

    @Test
    fun reviewedHandoffIsBoundToSessionAndCanBeConsumedOnlyOnce() {
        val owner = Any()
        val otherSession = Any()
        val handoff = WebDavDownloadHandoff(
            owner,
            "https://dav.example/dav/team/a.txt".toHttpUrl(),
            "a.txt",
            1
        )
        assertFalse(handoff.claim(otherSession))
        assertTrue(handoff.claim(owner))
        assertFalse(handoff.claim(owner))
        assertFalse(handoff.toString().contains("Authorization"))
    }

    @Test fun missingPropertiesUseUrlNameAndMissingHrefIsIgnored() {
        val root = "https://dav.example/dav/team/".toHttpUrl()
        val xml = """<d:multistatus xmlns:d="DAV:">
            <d:response><d:href>/dav/team/report.pdf</d:href><d:propstat><d:prop>
                <d:getcontentlength>42</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat></d:response>
            <d:response><d:propstat><d:prop/><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        </d:multistatus>""".toByteArray()
        val entry = (WebDavXml.parse(xml, root, root, Any()) as WebDavListing.Success).entries.single()
        assertEquals("report.pdf", entry.displayName)
        assertEquals(42L, entry.sizeBytes)
        org.junit.Assert.assertNull(entry.lastModified)
    }
}
