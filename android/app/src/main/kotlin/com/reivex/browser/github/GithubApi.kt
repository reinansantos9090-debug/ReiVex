package com.reivex.browser.github

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class GithubRepo(val owner: String, val name: String) {
    val fullName get() = "$owner/$name"

    companion object {
        fun projectLink(value: String): GithubRepo? {
            val url = value.trim().toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.host != "github.com" || url.port != 443 ||
                url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null) return null
            val parts = url.pathSegments.dropLastWhile(String::isEmpty)
            if (parts.size != 2 || parts.any { '/' in it }) return null
            return parse(parts[0] + "/" + parts[1].removeSuffix(".git"))
        }
        fun parse(value: String): GithubRepo? {
            val parts = value.trim().split('/')
            if (parts.size != 2) return null
            val (owner, name) = parts
            return GithubRepo(owner, name).takeIf {
                owner.matches(Regex("[a-zA-Z0-9-]{1,39}")) &&
                    name.matches(Regex("[a-zA-Z0-9_.-]{1,100}")) &&
                    name != "." && name != ".."
            }
        }
    }
}

internal data class GithubPage(val items: List<JSONObject>, val next: HttpUrl?)
internal data class GithubPublicResponse(
    val notModified: Boolean, val body: String, val link: String?, val etag: String?,
)
internal data class GithubDeviceCode(val code: String, val userCode: String, val interval: Long, val deadline: Long) {
    val verificationUrl = "https://github.com/login/device"
}
internal class GithubFailure(val status: Int, message: String) : IOException(message)
internal class GithubOAuthFailure(val code: String, message: String) : IOException(message)

internal fun JSONObject.arrayObjects(name: String) = optJSONArray(name).objects()
internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else List(length()) { optJSONObject(it) }.filterNotNull()

internal object GithubUrls {
    private val base = "https://api.github.com/".toHttpUrl()
    fun api(vararg parts: String): HttpUrl = base.newBuilder().apply {
        parts.forEach { part ->
            require(part.isNotEmpty() && part != "." && part != "..")
            addPathSegment(part)
        }
    }.build()

    fun isApi(url: HttpUrl): Boolean = url.isHttps && url.host == "api.github.com" && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() && url.fragment == null

    fun next(link: String?, origin: HttpUrl): HttpUrl? {
        if (link == null) return null
        return Regex("""<([^>]+)>\s*;\s*rel="next"""").find(link)?.groupValues?.get(1)
            ?.toHttpUrlOrNull()?.takeIf { candidate ->
                // Some endpoints switch from /repos/owner/name to /repositories/number in links.
                // Requests remain on the exact API origin and are never redirected.
                isApi(candidate) && candidate != origin
            }
    }

    fun signedJobLog(location: String?): HttpUrl? = location?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
            it.fragment == null && (it.host.endsWith(".actions.githubusercontent.com") ||
                it.host.matches(Regex("productionresultssa[0-9]+[.]blob[.]core[.]windows[.]net")))
    }

    fun web(value: String): String? = value.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.host == "github.com" && it.port == 443 &&
            it.username.isEmpty() && it.password.isEmpty()
    }?.toString()
}

internal data class GithubLogPreview(val text: String, val truncated: Boolean) {
    companion object {
        fun sanitize(value: String, bearer: String): String = value
            .replace(Regex("\u001B\\[[0-?]*[ -/]*[@-~]"), "")
            .replace(bearer, "[oculto]")
            .replace(Regex("""(?i)\b(?:gh[pousr]_|github_pat_|AKIA|ASIA)[A-Za-z0-9_]{12,}\b"""), "[oculto]")
            .replace(Regex("""(?im)((?:password|passwd|secret|api[_-]?key|token|authorization)\s*[:=]\s*)[^\r\n]*"""),
                "$1[oculto]")
            .replace(Regex("""(?i)https://[^\s?#]+\?[^\s]+"""), "[URL com parâmetros oculta]")
            .replace(Regex("""(?s)-----BEGIN [A-Z ]+PRIVATE KEY-----.*?(?:-----END [A-Z ]+PRIVATE KEY-----|\z)"""),
                "[chave oculta]")
            .filter { it >= ' ' || it == '\n' || it == '\t' }
    }
}

internal class GithubApi(builder: OkHttpClient.Builder = OkHttpClient.Builder()) {
    private data class Payload(
        val code: Int, val body: String, val link: String?, val location: String?, val truncated: Boolean, val etag: String?
    )
    private val http = builder
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun start(clientId: String): GithubDeviceCode {
        require(clientId.matches(Regex("[A-Za-z0-9_]{4,128}")))
        val json = oauth("login/device/code", "client_id" to clientId)
        val interval = json.optLong("interval", 5).coerceAtLeast(5)
        val lifetime = json.getLong("expires_in").coerceIn(1, 3600)
        return GithubDeviceCode(
            json.getString("device_code"), json.getString("user_code"), interval,
            SystemClock.elapsedRealtime() + lifetime * 1000
        )
    }

    suspend fun await(clientId: String, device: GithubDeviceCode): JSONObject {
        var interval = device.interval
        while (true) {
            val left = device.deadline - SystemClock.elapsedRealtime()
            if (left <= interval * 1000) {
                delay(left.coerceAtLeast(0))
                throw GithubOAuthFailure("expired_token", "O código expirou. Gere outro para tentar novamente.")
            }
            delay(interval * 1000)
            try {
                return oauth(
                    "login/oauth/access_token",
                    "client_id" to clientId, "device_code" to device.code,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
                )
            } catch (failure: GithubOAuthFailure) {
                when (failure.code) {
                    "authorization_pending" -> Unit
                    "slow_down" -> interval += 5
                    else -> throw failure
                }
            }
        }
    }

    suspend fun refresh(clientId: String, refreshToken: String): JSONObject = oauth(
        "login/oauth/access_token", "client_id" to clientId,
        "grant_type" to "refresh_token", "refresh_token" to refreshToken
    )

    private suspend fun oauth(path: String, vararg form: Pair<String, String>): JSONObject {
        val request = Request.Builder().url("https://github.com/$path")
            .header("Accept", "application/json")
            .post(FormBody.Builder().apply { form.forEach { (name, value) -> add(name, value) } }.build())
            .build()
        val result = send(request)
        val json = runCatching { JSONObject(result.body) }.getOrNull()
        val code = json?.optString("error")?.takeIf(String::isNotEmpty)
        if (code != null) throw GithubOAuthFailure(code, when (code) {
            "access_denied" -> "Autorização recusada no GitHub."
            "expired_token", "bad_refresh_token" -> "A sessão expirou. Conecte a conta novamente."
            "device_flow_disabled" -> "A GitHub App não habilitou a autorização pelo dispositivo."
            "incorrect_client_credentials" -> "O identificador da GitHub App não foi aceito."
            else -> "A autorização no GitHub não foi concluída."
        })
        if (result.code !in 200..299 || json == null) throw GithubFailure(
            result.code, "Não foi possível concluir a autorização no GitHub (HTTP ${result.code})."
        )
        return json
    }

    suspend fun publicCacheGet(url: HttpUrl, etag: String?): GithubPublicResponse {
        val response = rest(url, token = null, etag = etag)
        return GithubPublicResponse(response.code == 304, response.body, response.link, response.etag)
    }

    suspend fun json(url: HttpUrl, token: String?): JSONObject = JSONObject(rest(url, token).body)

    suspend fun page(url: HttpUrl, token: String?, envelope: String? = null): GithubPage {
        val result = rest(url, token)
        val items = if (envelope == null) JSONArray(result.body).objects() else JSONObject(result.body).arrayObjects(envelope)
        return GithubPage(items, GithubUrls.next(result.link, url))
    }

    suspend fun change(url: HttpUrl, token: String, method: String, fields: JSONObject) {
        require(method == "POST" || method == "PATCH")
        rest(url, token, method, fields)
    }

    suspend fun jobLog(repo: GithubRepo, job: Long, bearer: String): GithubLogPreview {
        require(job > 0 && bearer.isNotBlank())
        val first = send(apiRequest(
            GithubUrls.api("repos", repo.owner, repo.name, "actions", "jobs", job.toString(), "logs"),
            bearer
        ).build(), max = 4096, allowPreview = true)
        val signed = GithubUrls.signedJobLog(first.location)
            ?.takeIf { first.code == 302 }
            ?: throw GithubFailure(first.code, "Log indisponível. Confira a permissão de Actions ou abra o job no GitHub.")
        // New request, no auth header, no redirect following, and no credential-bearing request is reused.
        // The temporary URL is neither returned nor persisted.
        val downloaded = send(
            Request.Builder().url(signed).header("Accept", "text/plain").build(),
            max = 48 * 1024, allowPreview = true
        )
        if (downloaded.code !in 200..299) {
            throw GithubFailure(downloaded.code, "Não foi possível baixar a prévia do log. Abra o job no GitHub.")
        }
        return GithubLogPreview(GithubLogPreview.sanitize(downloaded.body, bearer), downloaded.truncated)
    }

    private fun apiRequest(url: HttpUrl, token: String?): Request.Builder {
        require(GithubUrls.isApi(url))
        return Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .apply { if (token != null) header("Authorization", "Bearer $token") }
    }

    private suspend fun rest(
        url: HttpUrl, token: String?, method: String = "GET", fields: JSONObject? = null, etag: String? = null
    ): Payload {
        val request = apiRequest(url, token).method(method, fields?.toString()?.toRequestBody("application/json".toMediaType()))
            .apply { if (etag != null && method == "GET" && token == null) header("If-None-Match", etag) }
            .build()
        return send(request).also {
            if (it.code !in 200..299 && !(it.code == 304 && etag != null)) throw GithubFailure(it.code, when (it.code) {
                401 -> "O GitHub não aceitou esta sessão. Conecte a conta novamente."
                403 -> "Acesso negado ou limite do GitHub atingido. Confira as permissões e tente mais tarde."
                404 -> "Não encontrado ou sem permissão de acesso."
                409 -> "O GitHub informou um conflito ou que o repositório ainda está vazio."
                422 -> "O GitHub não aceitou os dados ou a referência informada."
                429 -> "Limite temporário do GitHub atingido. Tente mais tarde."
                else -> "A solicitação ao GitHub falhou (HTTP ${it.code})."
            })
        }
    }

    private suspend fun send(
        request: Request, max: Long = 4L * 1024 * 1024, allowPreview: Boolean = false
    ): Payload = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    val payload = response.use {
                        // Prevent large or truncated API payloads from exhausting memory.
                        val body = it.body
                        val overLimit = body != null && body.source().request(max + 1)
                        if (overLimit && !allowPreview) {
                            throw GithubFailure(it.code, "Resposta grande demais. Abra o item no GitHub.")
                        }
                        val contents = if (overLimit) checkNotNull(body).source().readUtf8(max) else body?.string().orEmpty()
                        Payload(it.code, contents, it.header("Link"), it.header("Location"), overLimit, it.header("ETag"))
                    }
                    continuation.resume(payload)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }
}
