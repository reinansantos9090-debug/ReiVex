package com.reivex.browser.projects

import com.reivex.browser.github.GithubApi
import com.reivex.browser.github.GithubRepo
import com.reivex.browser.github.GithubUrls
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject

internal enum class ProjectCommitPeriod(val days: Int) { WEEK(7), MONTH(30) }

internal data class ProjectCommitDay(val date: String, val count: Int)
internal data class ProjectCommitFrequency(
    val period: ProjectCommitPeriod,
    val days: List<ProjectCommitDay>,
    val observedAt: Long,
    val partial: Boolean,
)

internal class ProjectCommitWindow private constructor(
    private val period: ProjectCommitPeriod,
    private val first: Long,
    private val observedAt: Long,
) {
    val since: String get() = format(first)
    val until: String get() = format(observedAt)

    fun aggregate(rows: List<JSONObject>, nextPage: Boolean): ProjectCommitFrequency {
        val dates = IntArray(period.days)
        val seen = hashSetOf<String>()
        // A max-size page is conservatively partial even if a pagination header was omitted.
        var partial = nextPage || rows.size >= PAGE_SIZE
        val parser = commitDateFormat()
        for (row in rows.take(PAGE_SIZE)) {
            val sha = row.optString("sha")
            val raw = row.optJSONObject("commit")?.optJSONObject("committer")?.optString("date").orEmpty()
            val timestamp = if (COMMIT_DATE.matches(raw)) runCatching { parser.parse(raw)?.time }.getOrNull() else null
            if (!SHA.matches(sha) || timestamp == null) {
                partial = true
                continue
            }
            if (timestamp < first || timestamp > observedAt) {
                partial = true
                continue
            }
            if (seen.add(sha)) dates[((timestamp - first) / DAY).toInt()]++
        }
        return ProjectCommitFrequency(period, dates.mapIndexed { index, count ->
            ProjectCommitDay(format(first + index * DAY).take(10), count)
        }, observedAt, partial)
    }

    companion object {
        const val PAGE_SIZE = 100
        private const val DAY = 86_400_000L
        private val SHA = Regex("[a-f0-9]{40}")
        private val COMMIT_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")
        private fun commitDateFormat() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        private fun format(epoch: Long) = commitDateFormat().format(Date(epoch))
        fun create(period: ProjectCommitPeriod, now: Long): ProjectCommitWindow =
            ProjectCommitWindow(period, now - now % DAY - (period.days - 1) * DAY, now)
    }
}

/** Public, anonymous, explicitly requested and bounded to one page of the official REST API. */
internal class ProjectCommitFrequencySource(
    private val api: GithubApi = GithubApi(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun read(repo: GithubRepo, period: ProjectCommitPeriod): ProjectCommitFrequency {
        val window = ProjectCommitWindow.create(period, now())
        // Without sha GitHub uses the default branch. The shared client disables redirects and retries.
        val url = GithubUrls.api("repos", repo.owner, repo.name, "commits").newBuilder()
            .addQueryParameter("per_page", ProjectCommitWindow.PAGE_SIZE.toString())
            .addQueryParameter("since", window.since)
            .addQueryParameter("until", window.until)
            .build()
        val page = api.page(url, token = null)
        return window.aggregate(page.items, nextPage = page.next != null)
    }
}
