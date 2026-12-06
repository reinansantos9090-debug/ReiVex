package com.reivex.browser.filehub

/** Small decision/presentation policy shared by the SAF-backed favorite store and host tests. */
internal object LocalFolderFavoritePolicy {
    const val MAX_FAVORITES = 32
    const val MAX_URI_LENGTH = 2048
    const val MAX_LABEL_LENGTH = 120

    enum class Availability { AVAILABLE, INVALID, ACCESS_UNAVAILABLE, NOT_DIRECTORY }
    enum class AddResult { ADDED, ALREADY_SAVED, INVALID_URI, NOT_LOCAL_TREE, ACCESS_UNAVAILABLE, NOT_DIRECTORY, LIMIT_REACHED }

    /** Accept only Android's built-in local storage/document providers; remote providers stay out. */
    fun isLocalProvider(authority: String?): Boolean = authority in LOCAL_AUTHORITIES

    fun isUriWithinLimit(raw: String): Boolean = raw.isNotEmpty() && raw.length <= MAX_URI_LENGTH

    fun addResult(
        isTreeUri: Boolean,
        localProvider: Boolean,
        existingReadGrant: Boolean,
        isDirectory: Boolean,
        canRead: Boolean,
        alreadySaved: Boolean,
        count: Int,
    ): AddResult = when {
        !isTreeUri || !localProvider -> AddResult.NOT_LOCAL_TREE
        !existingReadGrant -> AddResult.ACCESS_UNAVAILABLE
        !isDirectory || !canRead -> AddResult.NOT_DIRECTORY
        alreadySaved -> AddResult.ALREADY_SAVED
        count >= MAX_FAVORITES -> AddResult.LIMIT_REACHED
        else -> AddResult.ADDED
    }

    fun availability(isValidTree: Boolean, hasExistingReadGrant: Boolean, isDirectory: Boolean, canRead: Boolean): Availability = when {
        !isValidTree -> Availability.INVALID
        !hasExistingReadGrant || !canRead -> Availability.ACCESS_UNAVAILABLE
        !isDirectory -> Availability.NOT_DIRECTORY
        else -> Availability.AVAILABLE
    }

    /** Display the provider's current name so SAF renames are reflected without storing a path/name. */
    fun displayLabel(availability: Availability, currentName: String?): String = when (availability) {
        Availability.INVALID -> "Pasta inválida"
        Availability.ACCESS_UNAVAILABLE -> "Pasta indisponível"
        Availability.NOT_DIRECTORY -> "Pasta não disponível"
        Availability.AVAILABLE -> currentName.orEmpty().takeIf { name ->
            name.none { it.isISOControl() || it == '/' || it == '\\' }
        }.orEmpty().take(MAX_LABEL_LENGTH).trim().ifBlank { "Pasta local" }
    }

    private val LOCAL_AUTHORITIES = setOf(
        "com.android.externalstorage.documents",
        "com.android.providers.downloads.documents",
        "com.android.providers.media.documents",
    )
}
