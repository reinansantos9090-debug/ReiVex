package com.reivex.browser.downloads

import android.content.Context
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.proxy.DownloadProxyConfig
import com.reivex.browser.proxy.DownloadProxyFailure
import com.reivex.browser.proxy.DownloadProxyPolicy
import com.reivex.browser.proxy.DownloadProxyProtocol
import org.json.JSONObject

internal data class BrowserSiteDownloadRule(
    val connections: Int? = null,
    val rateKiB: Int? = null,
    val downloadUserAgent: String? = null,
    val destination: String? = null,
    val blockMagnetHandoff: Boolean = false,
    val proxy: DownloadProxyConfig? = null,
    val omitProfileCookies: Boolean = false,
) {
    val empty: Boolean get() = connections == null && rateKiB == null && downloadUserAgent == null &&
        destination == null && !blockMagnetHandoff && proxy == null && !omitProfileCookies
    override fun toString() = "BrowserSiteDownloadRule(configured)"
}

internal fun siteTransferOrigin(url: String): String? =
    BrowserSiteManagerPolicy.addressOrigin(url)

internal fun siteTransferApplies(isProfileBound: Boolean, sourceUrl: String, origin: String): Boolean =
    isProfileBound && siteTransferOrigin(sourceUrl) == origin

internal fun siteTransferBlocksMagnet(
    loadedOrigin: String?, ruleOrigin: String, rule: BrowserSiteDownloadRule?, privateMode: Boolean,
): Boolean = !privateMode && loadedOrigin?.let(::siteTransferOrigin) == ruleOrigin && rule?.blockMagnetHandoff == true

internal class BrowserSiteDownloadRulesStore(
    context: Context,
    private val codec: DownloadSecretCodec = DownloadSecrets,
) {
    private val app = context.applicationContext
    private fun prefs(profileId: String) =
        BrowserCustomUserAgent.sessionPreferences(app, profileId)
            ?.takeIf { BrowserProfileRepository(app).profile(profileId) != null }

    fun savedOrigins(profileId: String): Set<String> = prefs(profileId)?.all?.keys.orEmpty()
        .asSequence().filter { it.startsWith(PREFIX) }.map { it.removePrefix(PREFIX) }
        .filter { siteTransferOrigin(it) == it }.take(MAX_RULES).toSet()

    fun blocksMagnet(profileId: String, loadedUrl: String): Boolean {
        val origin = siteTransferOrigin(loadedUrl) ?: return false
        return runCatching {
            prefs(profileId)?.getString(PREFIX + origin, null)?.let(::JSONObject)?.optBoolean("blockMagnetHandoff") == true
        }.getOrDefault(false)
    }

    fun read(profileId: String, sourceUrl: String): BrowserSiteDownloadRule? {
        val origin = siteTransferOrigin(sourceUrl) ?: return null
        val p = prefs(profileId) ?: return null
        return try {
            val record = p.getString(PREFIX + origin, null) ?: return null
            val row = JSONObject(record)
            val protected = row.optString("proxy").takeIf(String::isNotBlank)?.let { encrypted ->
                val proxy = JSONObject(codec.decrypt(encrypted))
                DownloadProxyPolicy.parse(proxy.getString("host"), proxy.getInt("port").toString(),
                    proxy.getString("username"), proxy.getString("password"),
                    DownloadProxyProtocol.valueOf(proxy.getString("protocol")))
            }
            BrowserSiteDownloadRule(
                connections = row.optInt("connections").takeIf { it in downloadHostConnectionChoices && it > 0 },
                rateKiB = row.optInt("rateKiB").takeIf { it in downloadDomainRateChoicesKiB },
                downloadUserAgent = BrowserCustomUserAgent.validate(row.optString("downloadUserAgent")),
                destination = row.optString("destination").takeIf(DownloadCustomCategoryPolicy::safeTreeText),
                blockMagnetHandoff = row.optBoolean("blockMagnetHandoff"),
                proxy = protected,
                omitProfileCookies = row.optBoolean("omitProfileCookies"),
            )
        } catch (_: Exception) {
            // Do not use a default route if an explicitly saved site route cannot be read.
            throw DownloadProxyFailure(true, "Não foi possível abrir as regras deste site no perfil original.")
        }
    }

    fun write(profileId: String, origin: String, rule: BrowserSiteDownloadRule) {
        require(siteTransferOrigin(origin) == origin) { "Informe a origem HTTPS exata." }
        require(rule.connections == null || rule.connections in downloadHostConnectionChoices && rule.connections > 0)
        require(rule.rateKiB == null || rule.rateKiB in downloadDomainRateChoicesKiB)
        require(rule.downloadUserAgent == null || BrowserCustomUserAgent.validate(rule.downloadUserAgent) == rule.downloadUserAgent)
        require(rule.destination == null || DownloadCustomCategoryPolicy.safeTreeText(rule.destination) &&
            selectedDownloadTree(app, rule.destination) != null) { "Autorize novamente a pasta deste site." }
        val p = checkNotNull(prefs(profileId)) { "O perfil não está disponível." }
        synchronized(lock) {
            val key = PREFIX + origin
            check(p.contains(key) || rule.empty || savedOrigins(profileId).size < MAX_RULES) { "Limite de regras do perfil atingido." }
            val edit = p.edit()
            if (rule.empty) edit.remove(key)
            else {
                val data = JSONObject()
                    .put("connections", rule.connections)
                    .put("rateKiB", rule.rateKiB)
                    .put("downloadUserAgent", rule.downloadUserAgent)
                    .put("destination", rule.destination)
                    .put("blockMagnetHandoff", rule.blockMagnetHandoff)
                    .put("omitProfileCookies", rule.omitProfileCookies)
                rule.proxy?.let { proxy ->
                    data.put("proxy", codec.encrypt(JSONObject().put("host", proxy.host).put("port", proxy.port)
                        .put("username", proxy.username).put("password", proxy.password)
                        .put("protocol", proxy.protocol.name).toString()))
                }
                edit.putString(key, data.toString())
            }
            check(edit.commit()) { "Não foi possível salvar as regras deste site." }
        }
    }

    private companion object {
        const val PREFIX = "browser.site_transfer_v1:"
        const val MAX_RULES = 32
        val lock = Any()
    }
}
