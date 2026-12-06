package com.reivex.browser.downloads

/**
 * Bounded, side-effect-free preview policy for an explicitly requested filename rule.
 * Callers must require confirmation and apply the result only to an eligible new download;
 * the destination store must independently handle collisions.
 */
internal object DownloadRenameRule {
    const val MAX_FILENAME_LENGTH = 200
    const val MAX_LITERAL_LENGTH = 64

    sealed interface Operation {
        data class Prefix(val literal: String) : Operation
        data class SuffixBeforeExtension(val literal: String) : Operation
        data class ReplaceLiteral(val find: String, val replacement: String) : Operation
    }

    enum class Status {
        READY,
        DISABLED,
        INVALID_FILENAME,
        INVALID_RULE,
        NOT_APPLICABLE,
        UNCHANGED,
        TOO_LONG,
    }

    data class Preview(
        val originalFilename: String,
        val proposedFilename: String?,
        val status: Status,
    )

    /** Preview never mutates a file or record. Rules are opt-in and disabled by default. */
    fun preview(filename: String, enabled: Boolean = false, operation: Operation): Preview {
        if (!enabled) return Preview(filename, null, Status.DISABLED)
        if (!isSafeFilename(filename)) return Preview(filename, null, Status.INVALID_FILENAME)
        if (!isValid(operation)) return Preview(filename, null, Status.INVALID_RULE)

        val suffix = extension(filename)
        val dot = (filename.length - suffix.length).takeIf { suffix.isNotEmpty() }
        val stem = if (dot == null) filename else filename.substring(0, dot)
        val extension = if (dot == null) "" else filename.substring(dot)
        val changedStem = when (operation) {
            is Operation.Prefix -> operation.literal + stem
            is Operation.SuffixBeforeExtension -> stem + operation.literal
            is Operation.ReplaceLiteral -> {
                if (!stem.contains(operation.find)) return Preview(filename, null, Status.NOT_APPLICABLE)
                stem.replace(operation.find, operation.replacement)
            }
        }
        val candidate = changedStem + extension
        if (candidate == filename) return Preview(filename, filename, Status.UNCHANGED)
        if (candidate.length > MAX_FILENAME_LENGTH) return Preview(filename, null, Status.TOO_LONG)
        if (!isSafeFilename(candidate) || !candidate.endsWith(extension)) {
            return Preview(filename, null, Status.INVALID_RULE)
        }
        return Preview(filename, candidate, Status.READY)
    }

    /** Returns a proposed leaf name only after explicit confirmation and caller eligibility. */
    fun confirmedFilename(preview: Preview, explicitlyConfirmed: Boolean, eligibleNewItem: Boolean): String? =
        preview.proposedFilename?.takeIf {
            preview.status == Status.READY && explicitlyConfirmed && eligibleNewItem
        }

    private fun isValid(operation: Operation): Boolean = when (operation) {
        is Operation.Prefix -> isSafeLiteral(operation.literal)
        is Operation.SuffixBeforeExtension -> isSafeLiteral(operation.literal)
        is Operation.ReplaceLiteral -> operation.find.isNotEmpty() &&
            operation.find.length <= MAX_LITERAL_LENGTH && isSafeLiteral(operation.find) &&
            operation.replacement.length <= MAX_LITERAL_LENGTH &&
            (operation.replacement.isEmpty() || isSafeLiteral(operation.replacement))
    }

    private fun isSafeLiteral(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_LITERAL_LENGTH &&
            value.none { it.isISOControl() || it in FORBIDDEN_FILENAME_CHARS } &&
            value != "." && value != ".." && !value.startsWith('/') && !value.startsWith('\\')

    internal fun isSafeFilename(value: String): Boolean {
        if (value.isEmpty() || value != value.trim() || value.length > MAX_FILENAME_LENGTH || value == "." || value == "..") return false
        if (value.startsWith('.') || value.endsWith('.') || value.endsWith(' ')) return false
        if (value.any { it.isISOControl() || it in FORBIDDEN_FILENAME_CHARS }) return false
        val stem = value.substringBeforeLast('.', value)
        if (stem.isBlank()) return false
        val deviceName = stem.substringBefore('.').trimEnd(' ', '.').uppercase()
        if (deviceName in WINDOWS_RESERVED_NAMES || deviceName.matches(WINDOWS_NUMBERED_RESERVED)) return false
        return true
    }

    internal fun extension(filename: String): String =
        COMPOUND_EXTENSIONS.firstOrNull { filename.endsWith(it, ignoreCase = true) && filename.length > it.length }
            ?.let { filename.takeLast(it.length) }
            ?: filename.lastIndexOf('.').takeIf { it > 0 }?.let(filename::substring).orEmpty()

    private val COMPOUND_EXTENSIONS = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz4", ".tar.lz")
    private val FORBIDDEN_FILENAME_CHARS = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
    private val WINDOWS_NUMBERED_RESERVED = Regex("(?:COM|LPT)[1-9]")
    private val WINDOWS_RESERVED_NAMES = setOf("CON", "PRN", "AUX", "NUL", "COM0", "LPT0")
}
