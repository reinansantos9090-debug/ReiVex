package com.reivex.browser.projects

import com.reivex.browser.github.GithubApi
import com.reivex.browser.github.GithubFailure
import com.reivex.browser.github.GithubRepo
import com.reivex.browser.github.GithubUrls
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class ProjectGithubFeed(val label: String, val path: String, val displayLimit: Int = 3) {
    COMMITS("Commits recentes", "commits"), PULLS("Pull requests abertas", "pulls"), ISSUES("Issues abertas", "issues");

    fun endpoint(repo: GithubRepo): HttpUrl = GithubUrls.api("repos", repo.owner, repo.name, path)
        .newBuilder().apply {
            addQueryParameter("per_page", if (this@ProjectGithubFeed == ISSUES) "8" else displayLimit.toString())
            if (this@ProjectGithubFeed != COMMITS) addQueryParameter("state", "open")
        }.build()
}

internal fun projectGithubLink(repo: GithubRepo, feed: ProjectGithubFeed, raw: String): String? {
    val url = GithubUrls.web(raw)?.toHttpUrlOrNull() ?: return null
    if (url.query != null || url.fragment != null) return null
    val chunks = url.pathSegments
    if (chunks.size != 4 || !chunks[0].equals(repo.owner, true) || !chunks[1].equals(repo.name, true)) return null
    val fits = when (feed) {
        ProjectGithubFeed.COMMITS -> chunks[2] == "commit" && chunks[3].matches(Regex("[0-9a-f]{40}"))
        ProjectGithubFeed.PULLS -> chunks[2] == "pull" && (chunks[3].toLongOrNull() ?: 0L) > 0L
        ProjectGithubFeed.ISSUES -> chunks[2] == "issues" && (chunks[3].toLongOrNull() ?: 0L) > 0L
    }
    return url.toString().takeIf { fits }
}

internal data class ProjectRemoteItem(val title: String, val url: String)
internal data class ProjectRemotePreview(
    val branches: String,
    val feeds: Map<ProjectGithubFeed, List<ProjectRemoteItem>>,
    val failed: Set<ProjectGithubFeed>,
    val observedAt: Long,
)

internal class ProjectGithubPreviewSource(private val api: GithubApi = GithubApi()) {
    suspend fun read(repo: GithubRepo): ProjectRemotePreview {
        val metadata = api.json(GithubUrls.api("repos", repo.owner, repo.name), null)
        if (metadata.opt("private") != false || metadata.optString("visibility") != "public" ||
            !metadata.optString("full_name").equals(repo.fullName, ignoreCase = true))
            throw GithubFailure(404, "A prévia em Projetos só aceita repositórios públicos.")
        val feeds = linkedMapOf<ProjectGithubFeed, List<ProjectRemoteItem>>()
        val failed = linkedSetOf<ProjectGithubFeed>()
        for (feed in ProjectGithubFeed.entries) {
            try {
                val page = api.page(feed.endpoint(repo), null)
                feeds[feed] = page.items.asSequence()
                    .filter { feed != ProjectGithubFeed.ISSUES || !it.has("pull_request") }
                    .mapNotNull { row ->
                        val url = projectGithubLink(repo, feed, row.optString("html_url")) ?: return@mapNotNull null
                        val title = if (feed == ProjectGithubFeed.COMMITS) {
                            row.optJSONObject("commit")?.optString("message").orEmpty()
                                .lineSequence().firstOrNull().orEmpty()
                        } else "#${row.optLong("number")} · ${row.optString("title")}"
                        ProjectRemoteItem(title.trim().take(170).ifBlank { "Ver no GitHub" }, url)
                    }.take(feed.displayLimit).toList()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed += feed
            }
        }
        if (feeds.isEmpty()) throw GithubFailure(503, "O GitHub não retornou dados para a prévia.")
        return ProjectRemotePreview(metadata.optString("default_branch").take(100), feeds, failed, System.currentTimeMillis())
    }
}
