package com.reivex.browser.proxy

import android.content.Context
import com.reivex.browser.downloads.DownloadSecretCodec
import com.reivex.browser.downloads.DownloadSecrets
import org.json.JSONObject

/** Preference and cipher are local only; no proxy information is added to portable backups/queue rows. */
internal class DownloadProxySettingsStore(
    context: Context,
    private val codec: DownloadSecretCodec = DownloadSecrets,
) {
    private val prefs = context.applicationContext.getSharedPreferences("download_http_proxy_v1", Context.MODE_PRIVATE)

    fun enabled(): Boolean = try {
        prefs.getBoolean("enabled", false)
    } catch (_: ClassCastException) {
        throw unavailable()
    }

    fun read(): DownloadProxyConfig? = try {
        decode(prefs.getString("config", null))
    } catch (_: Exception) {
        throw unavailable()
    }

    private fun decode(record: String?): DownloadProxyConfig? =
        record?.let(codec::decrypt)?.let(::JSONObject)?.let { spec ->
            DownloadProxyPolicy.parse(spec.getString("host"), spec.getInt("port").toString(),
                spec.getString("username"), spec.getString("password"))
        }

    fun openAttempt(): DownloadTransferProxy? {
        val snapshot = prefs.all
        return try {
            val enabled = snapshot["enabled"] as Boolean?
            if (enabled != true) null
            else DownloadTransferProxy(decode(snapshot["config"] as String?) ?: throw unavailable())
        } catch (_: Exception) {
            throw unavailable()
        }
    }

    @Synchronized
    fun save(enabled: Boolean, current: DownloadProxyConfig?) {
        require(!enabled || current != null)
        val record = current?.let { value ->
            codec.encrypt(JSONObject()
                .put("host", value.host).put("port", value.port)
                .put("username", value.username).put("password", value.password).toString())
        }
        check(prefs.edit().putBoolean("enabled", enabled).putString("config", record).commit())
    }

    fun disablePreservingConfig() {
        check(prefs.edit().putBoolean("enabled", false).commit())
    }

    fun clear() {
        check(prefs.edit().clear().commit())
    }

    private fun unavailable() = DownloadProxyFailure(
        true, "Não foi possível abrir a configuração do proxy. Revise ou desative o proxy em Configurações → Rede e limites.",
    )
}
