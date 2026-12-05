package com.reivex.browser.credentials

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCredentialFillRequestTest {
    private val url = "https://login.example/sign-in"
    private val page = BrowserCredentialFillRequest.Page("default", "tab-1", Any(), 4, url, url, true)
    private val form = BrowserCredentialFillRequest.Form(
        Any(), Any(), url, "https://login.example:443/session", "POST",
        topLevel = true, visibleEditableEmptyPair = true, targetsSelf = true, hasSubmitOverrides = false,
    )

    @Test fun comparesCanonicalHttpsHostAndPort() {
        assertEquals("https://login.example",
            BrowserCredentialFillRequest.exactHttpsOrigin("HTTPS://LOGIN.Example:443/path"))
        assertEquals("https://login.example:8443",
            BrowserCredentialFillRequest.exactHttpsOrigin("https://login.example:8443/path"))
        assertNotNull(BrowserCredentialFillRequest.review(page, form))
        assertNull(BrowserCredentialFillRequest.review(page, form.copy(actionUrl = "https://login.example:8443/session")))
        assertNull(BrowserCredentialFillRequest.review(page, form.copy(actionUrl = "https://sub.login.example/session")))
        for (address in listOf("http://login.example", "https://login.example./", "https://login.example:",
            "https://login.example:0", "https://login.example:65536", "https://login.example@other.example",
            "https://127.1", "https://login.example/%ZZ")) {
            assertNull(address, BrowserCredentialFillRequest.exactHttpsOrigin(address))
        }
    }

    @Test fun refusesIneligibleFormsAndUnavailablePages() {
        for (candidate in listOf(form.copy(topLevel = false), form.copy(visibleEditableEmptyPair = false),
            form.copy(targetsSelf = false), form.copy(hasSubmitOverrides = true), form.copy(method = "GET"),
            form.copy(documentUrl = "https://login.example/other"))) {
            assertNull(BrowserCredentialFillRequest.review(page, candidate))
        }
        assertNull(BrowserCredentialFillRequest.review(page.copy(foregroundNormalMainPage = false), form))
        assertNull(BrowserCredentialFillRequest.review(page.copy(currentUrl = url + "#other"), form))
        assertNull(BrowserCredentialFillRequest.review(page, null))
    }

    @Test fun confirmationAndSuccessfulAuthenticationPermitOneDispatch() {
        val request = requireNotNull(BrowserCredentialFillRequest.review(page, form))
        assertTrue(request.confirm(page, form))
        assertTrue(request.authenticated(true, page, form))
        assertTrue(request.canReadVault(page, form))
        assertTrue(request.consume(page, form))
        assertFalse(request.consume(page, form))

        val unconfirmed = requireNotNull(BrowserCredentialFillRequest.review(page, form))
        assertFalse(unconfirmed.authenticated(true, page, form))
        assertFalse(unconfirmed.canReadVault(page, form))
    }

    @Test fun cancelAndStaleSessionsCannotReadCredentials() {
        for (changed in listOf(page.copy(tabId = "tab-2"), page.copy(epoch = 5), page.copy(view = Any()),
            page.copy(profileId = "12345678-1234-1234-1234-123456789abc"),
            page.copy(foregroundNormalMainPage = false))) {
            val request = requireNotNull(BrowserCredentialFillRequest.review(page, form))
            assertTrue(request.confirm(page, form))
            assertFalse(request.authenticated(true, changed, form))
            assertFalse(request.canReadVault(page, form))
        }
        val cancelled = requireNotNull(BrowserCredentialFillRequest.review(page, form))
        assertTrue(cancelled.confirm(page, form))
        cancelled.cancel()
        assertFalse(cancelled.authenticated(true, page, form))
    }

    @Test fun rejectsDocumentOrFieldReplacementAndFormChangesAfterVaultRead() {
        for (changed in listOf(form.copy(document = Any()), form.copy(fields = Any()),
            form.copy(actionUrl = "https://login.example/different"), form.copy(hasSubmitOverrides = true))) {
            val request = requireNotNull(BrowserCredentialFillRequest.review(page, form))
            assertTrue(request.confirm(page, form))
            assertTrue(request.authenticated(true, page, form))
            assertTrue(request.canReadVault(page, form))
            assertFalse(request.consume(page, changed))
            assertFalse(request.consume(page, form))
        }
    }
}
