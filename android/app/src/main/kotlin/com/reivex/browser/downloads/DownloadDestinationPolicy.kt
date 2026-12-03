package com.reivex.browser.downloads

/** Grant checks use the exact tree rather than a provider-wide or path-prefix match. */
internal fun hasDownloadTreeGrant(
    requested: String,
    grants: Iterable<Triple<String, Boolean, Boolean>>,
): Boolean = requested.isNotBlank() && grants.any { (uri, read, write) ->
    uri == requested && read && write
}
