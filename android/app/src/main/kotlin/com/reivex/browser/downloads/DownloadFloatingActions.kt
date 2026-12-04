package com.reivex.browser.downloads

internal enum class DownloadFloatingAction { ADD, BROWSER }

// The optional shortcut can change its position, never replace the Add action.
internal fun downloadFloatingActions(
    showBrowser: Boolean,
    swapOrder: Boolean,
): List<DownloadFloatingAction> = when {
    !showBrowser -> listOf(DownloadFloatingAction.ADD)
    swapOrder -> listOf(DownloadFloatingAction.ADD, DownloadFloatingAction.BROWSER)
    else -> listOf(DownloadFloatingAction.BROWSER, DownloadFloatingAction.ADD)
}
