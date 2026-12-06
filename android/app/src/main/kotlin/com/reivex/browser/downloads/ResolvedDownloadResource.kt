package com.reivex.browser.downloads

import java.net.URI

/** A signed GitHub release asset may be re-authorized without changing its opaque asset identity. */
internal object ResolvedDownloadResource {
    private val releasePath = Regex("""/[^/]+/[^/]+/releases/download/[^/]+/[^/]+""")
    private val assetPath = Regex("""/github-production-release-asset/[0-9]+/[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}""")
    private val signingFields = setOf(
        "jwt", "response-content-disposition", "response-content-type", "rscd", "rsct", "se",
        "sig", "ske", "skoid", "sks", "skt", "sktid", "skv", "sp", "spr", "sr", "sv", "st",
    )

    private fun parse(raw: String): URI? = runCatching { URI(raw) }.getOrNull()

    private fun URI.isHttpsHost(expected: String): Boolean = scheme.equals("https", true) &&
        host.equals(expected, true) && (port == -1 || port == 443) && rawUserInfo == null && rawFragment == null

    fun publicGitHubAsset(source: String, resolved: String): String? {
        val original = parse(source) ?: return null
        val asset = parse(resolved) ?: return null
        if (!original.isHttpsHost("github.com") || original.rawQuery != null ||
            !releasePath.matches(original.rawPath.orEmpty()) ||
            !asset.isHttpsHost("release-assets.githubusercontent.com") || !assetPath.matches(asset.rawPath.orEmpty())) return null
        val query = asset.rawQuery?.takeIf { it.length in 1..16_384 } ?: return null
        val entries = query.split('&')
        val names = entries.map { it.substringBefore('=') }
        if (names.size != names.toSet().size || entries.any { '=' !in it || it.substringAfter('=').isEmpty() } ||
            names.any { it !in signingFields } || !names.containsAll(listOf("sig", "se", "sr"))) return null
        return "https://release-assets.githubusercontent.com${asset.rawPath}"
    }

    /** Do not drop query parameters on other redirects: they may identify a different file. */
    fun key(source: String, resolved: String): String = publicGitHubAsset(source, resolved) ?: resolved
}
