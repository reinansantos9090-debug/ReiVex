package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class StreamContainerPublicationPolicyTest {
    @Test fun directDownloadsNeverRemuxWhateverThePreference() {
        for (format in listOf("mp4","mkv")) for (ext in listOf("mp4","ts","mkv","avi","webm")) {
            assertFalse(DownloadPublicationPolicy.shouldRemux(false,ext,true,false,format))
        }
    }

    @Test fun adaptiveChoiceChangesContainerWithoutConvertingItTwice() {
        assertTrue(DownloadPublicationPolicy.shouldRemux(true,"mp4",true,true,"mkv"))
        assertTrue(DownloadPublicationPolicy.shouldRemux(true,"ts",true,true,"mkv"))
        assertTrue(DownloadPublicationPolicy.shouldRemux(true,"mkv",true,true,"mp4"))
        assertFalse(DownloadPublicationPolicy.shouldRemux(true,"mkv",true,true,"mkv"))
        assertFalse(DownloadPublicationPolicy.shouldRemux(true,"mp4",true,true,"mp4"))
        assertFalse(DownloadPublicationPolicy.shouldRemux(true,"ts",false,true,"mkv"))
    }

    @Test fun onlyAnAlreadyAssembledFileCanSkipTheNetworkAfterPause() {
        assertTrue(DownloadPublicationPolicy.assembledAdaptiveCanBeSaved("MKV","MKV",512,512,512))
        assertFalse(DownloadPublicationPolicy.assembledAdaptiveCanBeSaved("MP4","MKV",512,512,512))
        assertFalse(DownloadPublicationPolicy.assembledAdaptiveCanBeSaved("MKV","MKV",511,512,512))
        assertFalse(DownloadPublicationPolicy.assembledAdaptiveCanBeSaved("","MP4",512,512,512))
    }

    @Test fun missingOrUnknownPreferencePreservesLegacyMp4() {
        assertEquals(StreamOutputFormat.MP4, preferredStreamOutputFormat(null))
        assertEquals(StreamOutputFormat.MP4, preferredStreamOutputFormat("custom"))
        assertEquals(StreamOutputFormat.MKV, preferredStreamOutputFormat("MKV"))
    }
}
