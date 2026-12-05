package com.reivex.browser.nearby

import android.content.Context

internal data class NearbyDeviceIdentity(val name: String, val iconId: String) {
    val displayName: String get() = name.ifBlank { NearbyDeviceIdentityPolicy.DEFAULT_DISPLAY_NAME }
}

internal object NearbyDeviceIdentityPolicy {
    const val DEFAULT_DISPLAY_NAME = "Este aparelho"
    const val DEFAULT_ICON_ID = "devices"
    const val GENERIC_PAIR_LABEL = "ReiVex Android"
    const val MAX_NAME_CODE_POINTS = NearbySecurityPolicy.MAX_DEVICE_NAME_CHARS

    data class IconChoice(val id: String, val label: String)

    val availableIcons = listOf(
        IconChoice("devices", "Dispositivos"),
        IconChoice("phone", "Telefone"),
        IconChoice("computer", "Computador"),
        IconChoice("tablet", "Tablet"),
    )

    fun sanitizeName(input: String?): String {
        val normalized = java.text.Normalizer.normalize(input.orEmpty().take(256), java.text.Normalizer.Form.NFC)
        val result = StringBuilder()
        var pendingSpace = false
        var count = 0
        var offset = 0
        while (offset < normalized.length && count < MAX_NAME_CODE_POINTS) {
            val codePoint = normalized.codePointAt(offset)
            offset += Character.charCount(codePoint)
            if (Character.isISOControl(codePoint) || codePoint in 0xD800..0xDFFF || isBidiControl(codePoint)) continue
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                pendingSpace = result.isNotEmpty()
                continue
            }
            if (pendingSpace && count + 1 < MAX_NAME_CODE_POINTS) {
                result.append(' ')
                count++
            } else if (pendingSpace) break
            result.appendCodePoint(codePoint)
            pendingSpace = false
            count++
        }
        return result.toString().trim()
    }

    fun normalizeIcon(id: String?): String =
        id?.takeIf { candidate -> availableIcons.any { it.id == candidate } } ?: DEFAULT_ICON_ID

    fun normalize(name: String?, iconId: String?): NearbyDeviceIdentity =
        NearbyDeviceIdentity(sanitizeName(name), normalizeIcon(iconId))

    /** The existing authenticated /api/pair field is reused; custom names require per-pair opt-in. */
    fun pairingLabel(identity: NearbyDeviceIdentity, shareCustomName: Boolean): String =
        identity.name.takeIf { shareCustomName && it.isNotBlank() } ?: GENERIC_PAIR_LABEL

    private fun isBidiControl(codePoint: Int): Boolean =
        codePoint == 0x061C || codePoint == 0x200E || codePoint == 0x200F ||
            codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069 || codePoint in 0x206A..0x206F
}

/** Local-only preferences. Older installs without these keys keep a neutral label and default icon. */
internal class NearbyDeviceIdentityStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun read(): NearbyDeviceIdentity = NearbyDeviceIdentityPolicy.normalize(
        preferences.getString(KEY_NAME, null), preferences.getString(KEY_ICON, null),
    )

    fun write(name: String?, iconId: String?): NearbyDeviceIdentity {
        val normalized = NearbyDeviceIdentityPolicy.normalize(name, iconId)
        preferences.edit().putString(KEY_NAME, normalized.name).putString(KEY_ICON, normalized.iconId).apply()
        return normalized
    }

    private companion object {
        const val PREFERENCES = "nearby-device-identity"
        const val KEY_NAME = "local_name"
        const val KEY_ICON = "local_icon"
    }
}
