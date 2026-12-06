package com.reivex.browser.github

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.json.JSONObject

internal data class GithubPublicCounts(
    val repository: GithubRepo,
    val openPullRequests: Int,
    val openIssues: Int,
    val checkedAtMillis: Long,
) {
    fun encode(): String = JSONObject().put("repo", repository.fullName)
        .put("prs", openPullRequests).put("issues", openIssues).put("at", checkedAtMillis).toString()

    companion object {
        fun decode(text: String): GithubPublicCounts? = runCatching {
            val row = JSONObject(text)
            GithubPublicCounts(
                checkNotNull(GithubRepo.parse(row.getString("repo"))),
                row.getInt("prs").also { require(it >= 0) },
                row.getInt("issues").also { require(it >= 0) },
                row.getLong("at").also { require(it > 0) },
            )
        }.getOrNull()
    }
}

/** Read only explicitly requested public repositories. At most three requests, no pagination or auth. */
internal class GithubPublicCountsSource(
    private val fetchPublicJson: suspend (HttpUrl) -> JSONObject,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor() : this(anonymousFetcher())

    suspend fun fetch(requested: GithubRepo): GithubPublicCounts {
        require(GithubRepo.parse(requested.fullName) == requested)
        val metadata = fetchPublicJson(GithubUrls.api("repos", requested.owner, requested.name))
        val canonical = GithubRepo.parse(metadata.optString("full_name"))
        if (canonical == null || !canonical.fullName.equals(requested.fullName, ignoreCase = true) ||
            metadata.opt("private") != false || metadata.optString("visibility") != "public"
        ) throw GithubFailure(404, "Esta consulta só aceita repositórios públicos confirmados pelo GitHub.")

        // The repository-level open_issues_count includes PRs. Search separates the resource types;
        // total_count does not require iterating through results. Incomplete results are not counts.
        suspend fun count(type: String): Int {
            val url = GithubUrls.api("search", "issues").newBuilder()
                .addQueryParameter("q", "repo:${canonical.fullName} is:open is:$type")
                .addQueryParameter("per_page", "1")
                .build()
            val result = fetchPublicJson(url)
            val raw = result.opt("total_count")
            if (result.opt("incomplete_results") != false || raw !is Number ||
                raw.toLong() !in 0..Int.MAX_VALUE.toLong() || raw.toDouble() != raw.toLong().toDouble()
            ) throw GithubFailure(503, "O GitHub não retornou uma contagem completa. Tente mais tarde.")
            return raw.toInt()
        }

        val pulls = count("pr")
        val issues = count("issue")
        return GithubPublicCounts(canonical, pulls, issues, now())
    }

    companion object {
        private fun anonymousFetcher(): suspend (HttpUrl) -> JSONObject {
            val api = GithubApi()
            return { url -> api.json(url, token = null) }
        }
    }
}

/** Keeps only the last successful public snapshot. No account, access token or private data. */
internal class GithubDashboardMetricsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "reivex_public_github_metrics", Context.MODE_PRIVATE
    )

    suspend fun read(): GithubPublicCounts? = withContext(Dispatchers.IO) {
        prefs.getString("last_public_counts", null)?.let(GithubPublicCounts::decode)
    }

    suspend fun save(snapshot: GithubPublicCounts) = withContext(Dispatchers.IO) {
        prefs.edit().putString("last_public_counts", snapshot.encode()).apply()
    }
}
