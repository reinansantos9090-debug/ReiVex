package com.reivex.browser.downloads

/** Normal-browser address-bar placement. Invalid or absent stored values preserve the top default. */
internal enum class BrowserAddressBarPlacement(val preferenceValue: String) {
    TOP("top"),
    BOTTOM("bottom");

    companion object {
        const val PREF = "browser_address_bar_placement"

        fun fromPreference(value: String?): BrowserAddressBarPlacement =
            entries.firstOrNull { it.preferenceValue == value } ?: TOP
    }
}
