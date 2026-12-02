package com.reivex.browser.updates

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class ReleaseFailure(val messageForUser: String, val retryable: Boolean)
private class ReleaseRequestException(val failure: ReleaseFailure) : IOException(failure.messageForUser)

internal class GitHubReleaseClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS).build(),
) {
    // Deliberately public only. No authentication or reuse of credentials in this client.
    suspend fun list(source: ReleaseSource): List<ProjectRelease> {
        require(ReleaseSource.validRepo(source.repository))
        val (owner, repo) = source.repository.split('/')
        val results = mutableListOf<ProjectRelease>()
        for (page in 1..3) {
            val endpoint = HttpUrl.Builder().scheme("https").host("api.github.com")
                .addPathSegment("repos").addPathSegment(owner).addPathSegment(repo)
                .addPathSegment("releases").addQueryParameter("per_page", "20")
                .addQueryParameter("page", page.toString()).build()
            val request = Request.Builder().url(endpoint)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "ReiVex-Updates")
                .header("X-GitHub-Api-Version", "2022-11-28").build()
            val payload = requestJson(request)
            for (i in 0 until payload.length()) {
                val item = payload.optJSONObject(i) ?: continue
                if (item.optBoolean("draft") || (!source.includePrerelease && item.optBoolean("prerelease"))) continue
                decodeRelease(item)?.let(results::add)
            }
            if (payload.length() < 20 || results.size >= 20) break
        }
        return results.distinctBy { it.id }.take(20)
    }

    private suspend fun requestJson(request: Request): JSONArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw ReleaseRequestException(when (it.code) {
                            403, 429 -> ReleaseFailure("Limite ou acesso recusado pelo GitHub.", true)
                            404 -> ReleaseFailure("Repositório não encontrado ou não público.", false)
                            in 500..599 -> ReleaseFailure("GitHub temporariamente indisponível.", true)
                            else -> ReleaseFailure("Não foi possível ler essa origem (HTTP ${it.code}).", false)
                        })
                        val body = it.body ?: throw IOException("Empty response")
                        // Don't read arbitrarily large release assets or notes into memory.
                        val payload = body.source()
                        if (payload.request(2_000_001L)) throw ReleaseRequestException(
                            ReleaseFailure("A resposta do GitHub excedeu o limite de tamanho.", false),
                        )
                        JSONArray(payload.readUtf8())
                    }
                }
                result.fold(continuation::resume, continuation::resumeWithException)
            }
        })
    }

    companion object {
        fun failure(error: Exception): ReleaseFailure = when (error) {
            is ReleaseRequestException -> error.failure
            is IOException -> ReleaseFailure("Sem conexão com o GitHub neste momento.", true)
            else -> ReleaseFailure("Resposta inválida do GitHub.", false)
        }

        internal fun decodeRelease(item: JSONObject, fromCache: Boolean = false): ProjectRelease? {
            val id = item.optLong("id", 0)
            val tag = item.optString("tag_name", "").take(200)
            if (id <= 0 || tag.isBlank()) return null
            val assetJson = item.optJSONArray("assets") ?: JSONArray()
            return ProjectRelease(
                id = id, tag = tag, title = item.nonNullString("name").take(160).ifBlank { tag },
                notes = item.nonNullString("body").take(2500),
                publishedAt = item.nonNullString("published_at").take(32),
                prerelease = item.optBoolean("prerelease"),
                assets = (0 until minOf(assetJson.length(), 20)).mapNotNull { index ->
                    val a = assetJson.optJSONObject(index) ?: return@mapNotNull null
                    val name = a.optString("name", "").take(160)
                    if (name.isBlank()) null else ReleaseAsset(name, a.optLong("size", 0).coerceAtLeast(0))
                },
                opened = fromCache && item.optBoolean("opened"),
                installationConfirmed = fromCache && item.optBoolean("installationConfirmed"),
            )
        }
    }
}

private fun JSONObject.nonNullString(name: String): String =
    if (isNull(name)) "" else optString(name, "")
