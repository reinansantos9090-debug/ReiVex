package com.reivex.browser.downloads

import org.json.JSONObject

internal const val METALINK_PRIVATE_OWNER = "metalinkVerifiedGenerationV1"
internal const val METALINK_PREFIX_CHECKPOINT = "metalinkVerifiedPrefixV1"

internal fun JSONObject.hasVerifiedMetalinkOutput(): Boolean =
    has(METALINK_PRIVATE_OWNER) || has(METALINK_PREFIX_CHECKPOINT)

internal fun JSONObject.verifiedMetalinkOwnerGeneration(): Long? = when (val value = opt(METALINK_PRIVATE_OWNER)) {
    is Int -> value.toLong().takeIf { it >= 0 }
    is Long -> value.takeIf { it >= 0 }
    else -> null
}

/** During an opted-in transfer, the legacy content URI must never open the private working file. */
internal fun JSONObject.blocksVerifiedMetalinkPartialAccess(): Boolean =
    hasVerifiedMetalinkOutput() && (optString("state") != "COMPLETE" || optString("output").isBlank())
