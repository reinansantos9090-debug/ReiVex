package com.reivex.browser.activity.monitoring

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

internal enum class PublicActivityKind(val title: String, val endpoint: List<String>) {
    COMMITS("Novo commit observado", listOf("commits")),
    ISSUES("Nova issue observada", listOf("issues")),
    PULLS("Nova pull request observada", listOf("pulls")),
    WORKFLOWS("Nova execução de workflow observada", listOf("actions", "runs")),
}

internal fun normalizedPublicRepo(text: String): String? {
    val slug = text.trim().lowercase(java.util.Locale.ROOT)
    val valid = Regex("[a-z0-9][a-z0-9-]{0,38}/[a-z0-9_.-]{1,100}").matches(slug) &&
        slug.substringAfter('/') !in setOf(".", "..")
    return slug.takeIf { valid }
}

internal data class PublicRepositorySnapshot(val repositoryId: Long, val defaultBranch: String)
internal data class ActivitySlice(val ids: List<String>, val baseline: List<String>?, val maxNew: Int = 5) {
    // Without an overlapping anchor we cannot reliably distinguish unseen from old results.
    // Re-seed rather than flooding the local history or implying complete event coverage.
    fun newIds(): List<String> {
        if (baseline.isNullOrEmpty()) return emptyList()
        val previouslySeen = baseline.toHashSet()
        val anchor = ids.indexOfFirst { it in previouslySeen }
        if (anchor < 0) return emptyList()
        return ids.take(anchor).take(maxNew)
    }
}

internal class PublicActivityClient(
    private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS).build(),
) {
    suspend fun identify(slug: String): PublicRepositorySnapshot {
        val value = JSONObject(load(slug, emptyList()))
        val id = value.optLong("id", -1L)
        val branch = value.optString("default_branch", "")
        if (id <= 0 || branch.isBlank() || !value.has("private") || value.optBoolean("private", true) ||
            value.optString("visibility") != "public" || normalizedPublicRepo(value.optString("full_name")) != slug
        ) throw PublicActivityUnavailable()
        return PublicRepositorySnapshot(id, branch)
    }

    suspend fun sample(slug: String, source: PublicRepositorySnapshot, kind: PublicActivityKind): List<String> {
        val parameters = when (kind) {
            PublicActivityKind.COMMITS -> listOf("sha" to source.defaultBranch)
            PublicActivityKind.ISSUES, PublicActivityKind.PULLS ->
                listOf("state" to "all", "sort" to "created", "direction" to "desc")
            PublicActivityKind.WORKFLOWS -> emptyList()
        } + ("per_page" to "15")
        val body = load(slug, kind.endpoint, parameters)
        val rows = if (kind == PublicActivityKind.WORKFLOWS) {
            JSONObject(body).getJSONArray("workflow_runs")
        } else JSONArray(body)
        return (0 until minOf(rows.length(), 15)).mapNotNull { index ->
            val item = rows.optJSONObject(index) ?: return@mapNotNull null
            when (kind) {
                PublicActivityKind.COMMITS -> item.optString("sha").takeIf { it.matches(COMMIT_SHA) }
                PublicActivityKind.ISSUES -> if (item.has("pull_request")) null else item.positiveId()
                PublicActivityKind.PULLS, PublicActivityKind.WORKFLOWS -> item.positiveId()
            }
        }.distinct()
    }

    private suspend fun load(slug: String, path: List<String>, query: List<Pair<String, String>> = emptyList()): String =
        suspendCancellableCoroutine { continuation ->
            require(normalizedPublicRepo(slug) == slug)
            val url = HttpUrl.Builder().scheme("https").host("api.github.com").addPathSegment("repos").apply {
                slug.split('/').forEach { addPathSegment(it) }
                path.forEach { addPathSegment(it) }
                query.forEach { (key, value) -> addQueryParameter(key, value) }
            }.build()
            val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28").header("User-Agent", "ReiVex-Public-Activity")
                .header("Cache-Control", "no-cache").build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            when (it.code) {
                                409 -> if (path == PublicActivityKind.COMMITS.endpoint) return@use "[]" else throw PublicActivityUnavailable()
                                403, 404, 410, 429 -> throw PublicActivityUnavailable()
                            }
                            if (!it.isSuccessful) throw IOException("GitHub response unavailable")
                            val input = it.body?.source() ?: throw IOException("GitHub body unavailable")
                            if (input.request(1_000_001L)) throw IOException("GitHub response exceeded size limit")
                            input.readUtf8()
                        }
                    }
                    result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }

    companion object {
        private val COMMIT_SHA = Regex("[a-f0-9]{40}")
        private fun JSONObject.positiveId(): String? = optLong("id", -1L).takeIf { it > 0 }?.toString()
    }
}

internal class PublicActivityUnavailable : IOException()
