package com.reivex.browser.downloads;

import org.junit.Test;
import static org.junit.Assert.*;

public class SmartDownloadLinkTest {
    @Test public void allowsDirectFilesAndPlaylistsWithoutRewritingSignedUrls() {
        String url = "https://downloads.example.org/Anime.MP4?sig=X%2BY%3D&x=1";
        assertEquals(url, SmartDownloadLink.fromClipboard("  " + url + "\n"));
        assertEquals("https://example.org/a.zip", SmartDownloadLink.fromClipboard("https://example.org/a.zip"));
        assertEquals("https://example.org/a.m3u8", SmartDownloadLink.fromClipboard("https://example.org/a.m3u8"));
    }
    @Test public void onlyRecognizesClearlyDownloadableLinks() {
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/"));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/watch?file=a.mp4"));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/file.unknown"));
        assertNull(SmartDownloadLink.fromClipboard("senha e https://example.org/a.zip"));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/a.zip\nhttps://example.org/b.zip"));
    }
    @Test public void rejectsUnsafeOrOversizedInputs() {
        assertNull(SmartDownloadLink.fromClipboard(null));
        assertNull(SmartDownloadLink.fromClipboard("file:///private/a.zip"));
        assertNull(SmartDownloadLink.fromClipboard("https://user:secret@example.org/a.zip"));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org:65536/a.zip"));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/a.zip??" + new String(new char[16390]).replace('\0','a')));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/a%0A.zip"));
    }
    @Test public void canIncludeExtensionlessLinksAndRespectExcludedExtensions() {
        assertEquals("https://example.org/get?id=sample", SmartDownloadLink.fromClipboard(
            "https://example.org/get?id=sample", true, "zip"));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/a.ZIP?token=X", true, ".ZIP; mp4"));
        assertNull(SmartDownloadLink.fromClipboard("https://example.org/get?id=sample", false, ""));
        assertNull(SmartDownloadLink.fromClipboard("https://name:secret@example.org/get", true, ""));
    }
}
