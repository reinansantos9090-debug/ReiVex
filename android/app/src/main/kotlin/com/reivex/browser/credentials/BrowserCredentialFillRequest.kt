package com.reivex.browser.credentials

import java.net.URI

/**
 * Main-thread authorization gate. Takes observations only from a trusted renderer adapter.
 * A page-world JavaScript callback is not a trusted observation.
 */
internal class BrowserCredentialFillRequest private constructor(
    private val reviewedPage: Page,
    private val reviewedForm: Form,
    val origin: String,
) {
    data class Page(
        val profileId: String,
        val tabId: String,
        val view: Any,
        val epoch: Int,
        val committedUrl: String,
        val currentUrl: String,
        val foregroundNormalMainPage: Boolean,
    ) {
        override fun toString() = "BrowserCredentialFill.Page"
    }

    /** Tokens identify the original document and exact pair of controls, by reference. */
    data class Form(
        val document: Any,
        val fields: Any,
        val documentUrl: String,
        val actionUrl: String,
        val method: String,
        val topLevel: Boolean,
        val visibleEditableEmptyPair: Boolean,
        val targetsSelf: Boolean,
        val hasSubmitOverrides: Boolean,
    ) {
        override fun toString() = "BrowserCredentialFill.Form"
    }

    private enum class Stage { REVIEW, CONFIRMED, AUTHENTICATED, READING, CLOSED }
    private var stage = Stage.REVIEW

    fun confirm(page: Page?, form: Form?): Boolean =
        advance(Stage.REVIEW, Stage.CONFIRMED, page, form)

    fun authenticated(success: Boolean, page: Page?, form: Form?): Boolean {
        if (!success) {
            cancel()
            return false
        }
        return advance(Stage.CONFIRMED, Stage.AUTHENTICATED, page, form)
    }

    /** Check before vault IO. Call consume again with fresh observations after vault IO. */
    fun canReadVault(page: Page?, form: Form?): Boolean =
        advance(Stage.AUTHENTICATED, Stage.READING, page, form)

    /** One-shot gate immediately before dispatch. The renderer must still recheck atomically. */
    fun consume(page: Page?, form: Form?): Boolean =
        advance(Stage.READING, Stage.CLOSED, page, form)

    fun cancel() { stage = Stage.CLOSED }

    private fun advance(expected: Stage, next: Stage, page: Page?, form: Form?): Boolean {
        val valid = stage == expected && page != null && form != null &&
            page.view === reviewedPage.view && page == reviewedPage &&
            form.document === reviewedForm.document && form.fields === reviewedForm.fields &&
            form == reviewedForm && eligibleOrigin(page, form) == origin
        stage = if (valid) next else Stage.CLOSED
        return valid
    }

    companion object {
        fun review(page: Page?, form: Form?): BrowserCredentialFillRequest? {
            if (page == null || form == null) return null
            val origin = eligibleOrigin(page, form) ?: return null
            return BrowserCredentialFillRequest(page, form, origin)
        }

        private fun eligibleOrigin(page: Page, form: Form): String? {
            if (!page.foregroundNormalMainPage || !CredentialVaultPolicy.isProfileId(page.profileId) ||
                page.tabId.isBlank() || page.currentUrl != page.committedUrl ||
                form.documentUrl != page.committedUrl || !form.topLevel ||
                !form.visibleEditableEmptyPair || !form.targetsSelf || form.hasSubmitOverrides ||
                !form.method.equals("POST", ignoreCase = true)) return null
            val origin = exactHttpsOrigin(page.committedUrl) ?: return null
            return origin.takeIf { exactHttpsOrigin(form.actionUrl) == it }
        }

        private val authority = Regex("[A-Za-z0-9.-]+(?::[1-9][0-9]{0,4})?")
        private val dnsSuffix = Regex("[a-z][a-z0-9-]*")
        private val hexNumber = Regex("0x[0-9a-f]*")

        // The vault also accepts other host spellings. Refuse spellings whose Java URI and
        // browser origin semantics can differ, including trailing dots and numeric hosts.
        fun exactHttpsOrigin(url: String): String? {
            if (url.length !in 1..16_384 || url.any { it.isISOControl() || it.isWhitespace() || it == '\\' })
                return null
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            val suffix = host.substringAfterLast('.')
            if (uri.isOpaque || !uri.scheme.equals("https", ignoreCase = true) ||
                uri.rawUserInfo != null || uri.rawAuthority?.matches(authority) != true ||
                !suffix.matches(dnsSuffix) || suffix.matches(hexNumber) ||
                uri.port !in -1..65535 || uri.port == 0) return null
            return CredentialVaultPolicy.normalizeHttpsOrigin(url)
        }
    }
}
