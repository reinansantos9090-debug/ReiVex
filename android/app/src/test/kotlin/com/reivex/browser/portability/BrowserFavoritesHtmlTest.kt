package com.reivex.browser.portability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserFavoritesHtmlTest {
    @Test fun parsesNetscapeBookmarksAndFlattensNestedFolderPathDeterministically() {
        val html = """<!DOCTYPE NETSCAPE-Bookmark-file-1>
            <TITLE>Bookmarks</TITLE><H1>Bookmarks</H1><DL><p>
            <DT><H3>Work &amp; Study</H3><DL><p>
              <DT><A HREF="https://github.com/Owner/Repo?token=secret#private">Research &amp; Notes</A>
              <DT><H3>Nested</H3><DL><p>
                <DT><A HREF="https://example.org/private/path">Example</A>
              </DL><p>
            </DL><p></DL><p>"""
        val records = BrowserFavoritesHtml.decode(html.byteInputStream())
        assertEquals(2, records.size)
        assertEquals("https://github.com/Owner/Repo", records[0].url)
        assertEquals("Research & Notes", records[0].title)
        assertEquals(listOf("Work & Study"), records[0].folderPath)
        assertEquals("https://example.org/private/path", records[1].url)
        assertEquals(listOf("Work & Study", "Nested"), records[1].folderPath)
    }

    @Test fun unsafeSchemesCredentialsAndPrivateUrlPartsAreNotExported() {
        val html = """<DL><p>
            <DT><A HREF="javascript:alert(1)">script</A>
            <DT><A HREF="data:text/html,unsafe">data</A>
            <DT><A HREF="file:///etc/passwd">file</A>
            <DT><A HREF="https://user:pass@example.com/path">credential</A>
            <DT><A HREF="https://safe.example/path?access_token=secret#private">Safe &lt;Title&gt; &amp; "Text"</A>
            </DL><p>"""
        val parsed = BrowserFavoritesHtml.decode(html.byteInputStream())
        assertEquals(1, parsed.size)
        assertEquals("https://safe.example/path", parsed.single().url)
        assertEquals("Safe <Title> & \"Text\"", parsed.single().title)
        val encoded = BrowserFavoritesHtml.encode(parsed).toString(Charsets.UTF_8)
        assertTrue(encoded.contains("Safe &lt;Title&gt; &amp; &quot;Text&quot;"))
        assertTrue(!encoded.contains("access_token"))
        assertTrue(!encoded.contains("private"))
        assertTrue(!encoded.contains("javascript:"))
        assertEquals(parsed, BrowserFavoritesHtml.decode(encoded.byteInputStream()))
    }

    @Test fun enforcesInputBytesNestingAndBookmarkLimits() {
        assertTrue(runCatching {
            BrowserFavoritesHtml.decode(ByteArray(512 * 1024 + 1).inputStream())
        }.exceptionOrNull() is PortableBackupException)
        val deep = "<DL>" + "<H3>f</H3><DL>".repeat(13) + "</DL>".repeat(14)
        assertTrue(runCatching {
            BrowserFavoritesHtml.decode(deep.byteInputStream())
        }.exceptionOrNull() is PortableBackupException)
        val tooMany = buildString {
            append("<DL>")
            repeat(501) { index ->
                append("<A HREF=\"https://site").append(index).append(".example/\">site</A>")
            }
            append("</DL>")
        }
        assertTrue(runCatching {
            BrowserFavoritesHtml.decode(tooMany.byteInputStream())
        }.exceptionOrNull() is PortableBackupException)
    }

    @Test fun outputEscapesTitlesAndFolderNames() {
        val bytes = BrowserFavoritesHtml.encode(listOf(
            BrowserFavoriteHtmlBookmark(
                "https://safe.example/path?secret=1",
                "<Title & \"name\">",
                listOf("Folder < &", "Subfolder"),
            ),
        ))
        val html = bytes.toString(Charsets.UTF_8)
        assertTrue(html.contains("&lt;Title &amp; &quot;name&quot;&gt;"))
        assertTrue(html.contains("Folder &lt; &amp;"))
        assertTrue(!html.contains("secret="))
    }

    @Test fun ignoresNonBookmarkContentAndKeepsParentAfterUnnamedList() {
        val html = """<DL><DT><H3>Work</H3><DL>
            <!-- <A HREF="https://comment.example/">Ignored</A> -->
            <script>const value = '<A HREF="https://script.example/">Ignored</A>';</script>
            <DL><A HREF="https://site.example/first">First</A></DL>
            <A HREF="https://site.example/next">Next</A>
            </DL></DL>"""
        val records = BrowserFavoritesHtml.decode(html.byteInputStream())
        assertEquals(listOf("https://site.example/first", "https://site.example/next"), records.map { it.url })
        assertEquals(listOf(listOf("Work"), listOf("Work")), records.map { it.folderPath })
    }
}
