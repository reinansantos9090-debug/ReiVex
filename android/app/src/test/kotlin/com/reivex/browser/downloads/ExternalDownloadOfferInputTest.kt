package com.reivex.browser.downloads

import android.content.Intent
import org.junit.Assert.*
import org.junit.Test

class ExternalDownloadOfferInputTest {
    private val exact = "https://gateway.example/raw%2Ftoken/a+z!?b=1&a=%2B!"
    @Test fun exactSharedUrlIsNotTreatedAsProse() {
        val input = ExternalDownloadOfferInput.read(Intent.ACTION_SEND, null, " $exact\n")
        assertTrue(input.isolated)
        assertEquals(exact, input.exactUrl)
        assertEquals(exact, DownloadSourceSelection.incoming(
            listOf(exact), emptyList(), input.exactUrl).first().url)
    }

    @Test fun plainViewPreservesSourceAndInternalNavigationRemainsUnbound() {
        assertEquals(exact, ExternalDownloadOfferInput.read(Intent.ACTION_VIEW, exact, "title").exactUrl)
        assertFalse(ExternalDownloadOfferInput.read(null, exact, null).isolated)
        val wrapped = ExternalDownloadOfferInput.read(Intent.ACTION_SEND, null, "Título — $exact")
        assertTrue(wrapped.isolated)
        assertNull(wrapped.exactUrl)
        assertNull(ExternalDownloadOfferInput.read(Intent.ACTION_VIEW, "content://local", null).exactUrl)
    }

    @Test fun onlyOpaqueOrSignedSharesAndViewOffersRequireTheFirstWholeGet() {
        assertTrue(protectFirstExternalDownloadGet(false, exact))
        assertTrue(protectFirstExternalDownloadGet(false, "https://example.com/clip.mp4?token=opaque"))
        assertTrue(protectFirstExternalDownloadGet(true, "https://example.com/clip.mp4"))
        assertFalse(protectFirstExternalDownloadGet(false, "https://example.com/clip.mp4"))
        assertFalse(protectFirstExternalDownloadGet(false, "https://example.com/project.zip"))
    }

    @Test fun titleIsUsefulWithoutInventingAnExtensionOrReusingAUrl() {
        val url = "https://gateway.example/s/Aabb7DdEeFfGgHhIiJjKkLlMmNnOoPpQqRrSsTtUuVv"
        assertEquals("Animação de teste", externalDownloadSuggestedName("Animação de teste", url, "", ""))
        assertEquals("download", externalDownloadSuggestedName(exact, url, "", ""))
        assertEquals("Clipe.webm", externalDownloadSuggestedName("Animação de teste", url, "Clipe.webm", ""))
    }
}
