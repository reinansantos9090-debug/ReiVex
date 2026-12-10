package com.reivex.browser.proxy

import android.content.Context
import com.reivex.browser.downloads.DownloadSecretCodec
import com.reivex.browser.downloads.DownloadSecrets
import com.reivex.browser.profiles.isProfileId
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.json.JSONObject

/** Proxy secrets are local and ciphered, never exported with portable backups or queue rows. */
internal class DownloadProxySettingsStore(
    context: Context,
    private val codec: DownloadSecretCodec = DownloadSecrets,
) {
    private val prefs = context.applicationContext.getSharedPreferences("download_http_proxy_v1", Context.MODE_PRIVATE)

    fun enabled(profileId: String? = null): Boolean = try {
        prefs.getBoolean(key("enabled", profileId), false)
    } catch (_: ClassCastException) {
        throw unavailable()
    }

    fun read(profileId: String? = null): DownloadProxyConfig? = try {
        decode(prefs.getString(key("config", profileId), null))
    } catch (_: Exception) {
        throw unavailable()
    }

    private fun decode(record: String?): DownloadProxyConfig? =
        record?.let(codec::decrypt)?.let(::JSONObject)?.let { spec ->
            val protocol = if (!spec.has("protocol")) DownloadProxyProtocol.HTTP else
                DownloadProxyProtocol.valueOf(spec.getString("protocol"))
            DownloadProxyPolicy.parse(spec.getString("host"), spec.getInt("port").toString(),
                spec.getString("username"), spec.getString("password"), protocol)
        }

    /**
     * Read scope and input in one snapshot. Disabled profile policy inherits the global
     * route, not an implicit direct exception. Bad enabled ciphertext never downgrades.
     */
    fun openAttempt(profileId: String? = null, siteOverride: DownloadProxyConfig? = null): DownloadTransferProxy? {
        siteOverride?.let { return DownloadTransferProxy(it) }
        val snapshot = prefs.all
        return try {
            val chosenScope = if (profileId != null && (snapshot[key("enabled", profileId)] as Boolean?) == true) profileId
                else if ((snapshot["enabled"] as Boolean?) == true) null else return null
            DownloadTransferProxy(decode(snapshot[key("config", chosenScope)] as String?) ?: throw unavailable())
        } catch (_: Exception) {
            throw unavailable()
        }
    }

    @Synchronized
    fun save(enabled: Boolean, current: DownloadProxyConfig?, profileId: String? = null) {
        require(!enabled || current != null)
        val record = current?.let { value ->
            codec.encrypt(JSONObject()
                .put("host", value.host).put("port", value.port).put("protocol", value.protocol.name)
                .put("username", value.username).put("password", value.password).toString())
        }
        check(prefs.edit().putBoolean(key("enabled", profileId), enabled).putString(key("config", profileId), record).commit())
    }

    fun disablePreservingConfig(profileId: String? = null) {
        check(prefs.edit().putBoolean(key("enabled", profileId), false).commit())
    }

    fun clear(profileId: String? = null) {
        check(prefs.edit().remove(key("enabled", profileId)).remove(key("config", profileId)).commit())
    }

    private fun key(field: String, profileId: String?): String {
        if (profileId == null) return field
        require(profileId == DEFAULT_BROWSER_PROFILE_ID || isProfileId(profileId))
        return "$field.$profileId"
    }

    private fun unavailable() = DownloadProxyFailure(
        true, "Não foi possível abrir a configuração do proxy. Revise ou desative o proxy em Configurações → Rede e limites.",
    )
}
