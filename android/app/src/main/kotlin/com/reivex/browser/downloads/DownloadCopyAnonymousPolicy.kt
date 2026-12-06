package com.reivex.browser.downloads

internal const val DOWNLOAD_COPY_DIRECT_ONLY = "Cópias não usam sessões nem transmissões. Para usar outra origem, adicione uma tarefa nova."

/** An explicit copy must never consult the browser's implicit cookie store. */
internal suspend fun downloadCopyCookieProvider(
    anonymous: Boolean,
    fallback: suspend () -> DownloadCookieProvider,
): DownloadCookieProvider = if (anonymous) ({ _ -> null }) else fallback()

internal fun requireDownloadCopyDirectSource(
    url: String, headersPresent: Boolean, profileBound: Boolean, adaptive: Boolean,
) {
    val parsed = DownloadHttp.validateUrl(url)
    require(!headersPresent && !profileBound && !adaptive &&
        parsed.rawUserInfo == null && parsed.rawQuery == null && parsed.rawFragment == null &&
        !parsed.path.orEmpty().endsWith(".m3u8", ignoreCase = true) &&
        !parsed.path.orEmpty().endsWith(".mpd", ignoreCase = true)) {
        DOWNLOAD_COPY_DIRECT_ONLY
    }
}
