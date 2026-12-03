package com.reivex.browser.github

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest

internal data class GithubReadMark(val checkedAt: Long, val offline: Boolean) {
    fun combine(other: GithubReadMark?): GithubReadMark {
        if (other == null) return this
        if (offline != other.offline) return if (offline) this else other
        return GithubReadMark(minOf(checkedAt, other.checkedAt), offline)
    }
}

internal data class GithubCachedRead<T>(val value: T, val mark: GithubReadMark? = null)

internal data class GithubPublicScope(val repo: GithubRepo, val repositoryId: Long) {
    fun permits(url: HttpUrl): Boolean {
        if (!GithubUrls.isApi(url)) return false
        val segments = url.pathSegments
        val route = when {
            segments.size >= 4 && segments[0] == "repos" &&
                segments[1].equals(repo.owner, true) && segments[2].equals(repo.name, true) -> segments.drop(3)
            segments.size >= 3 && segments[0] == "repositories" && segments[1] == repositoryId.toString() -> segments.drop(2)
            else -> return false
        }
        if (url.queryParameterNames.any { it !in setOf("page", "per_page", "state", "sha") }) return false
        val n = route.size
        return when (route.first()) {
            "branches", "releases" -> n == 1
            "compare" -> n == 2
            "commits" -> n in 1..2 || (n == 3 && route[2] == "check-runs")
            "pulls" -> n == 1 || (n == 3 && route[1].toLongOrNull()?.let { it > 0 } == true &&
                route[2] in setOf("reviews", "files"))
            "issues" -> n == 1 || (n == 3 && route[1].toLongOrNull()?.let { it > 0 } == true &&
                route[2] == "comments")
            // Never save Actions data, OAuth, contents, signed URLs or other API responses.
            else -> false
        }
    }

    companion object {
        fun from(repo: GithubRepo, metadata: JSONObject): GithubPublicScope? {
            val actual = GithubRepo.parse(metadata.optString("full_name")) ?: return null
            val id = metadata.optLong("id")
            if (!actual.fullName.equals(repo.fullName, true) || id <= 0 ||
                metadata.opt("private") != false || metadata.optString("visibility") != "public"
            ) return null
            return GithubPublicScope(actual, id)
        }
    }
}

internal data class GithubPublicCacheRecord(val body: String, val link: String?, val etag: String?, val checkedAt: Long,
    val repositoryId: Long? = null,
) {
    fun encode(): ByteArray = JSONObject().put("body", body).put("link", link).put("etag", etag)
        .put("checkedAt", checkedAt).put("repositoryId", repositoryId).toString().encodeToByteArray()

    companion object {
        fun decode(bytes: ByteArray): GithubPublicCacheRecord? = runCatching {
            val value = JSONObject(bytes.decodeToString())
            GithubPublicCacheRecord(value.getString("body"), value.optString("link").takeIf { !value.isNull("link") },
                value.optString("etag").takeIf { !value.isNull("etag") && it.matches(Regex("[ -~]{1,256}")) },
                value.getLong("checkedAt"), value.optLong("repositoryId").takeIf { it > 0 })
        }.getOrNull()
    }
}

internal interface GithubPublicDisk {
    suspend fun read(repo: GithubRepo, url: HttpUrl): GithubPublicCacheRecord?
    suspend fun write(repo: GithubRepo, url: HttpUrl, record: GithubPublicCacheRecord)
    suspend fun purge(repo: GithubRepo)
    suspend fun clear()
}

internal class GithubPublicCacheDisk(private val dir: File) : GithubPublicDisk {
    constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "reivex-github-public-reads-v1"))

    override suspend fun read(repo: GithubRepo, url: HttpUrl): GithubPublicCacheRecord? = io {
        val file = path(repo, url)
        if (!file.isFile || file.length() !in 1..MAX_BYTES) return@io null
        GithubPublicCacheRecord.decode(file.readBytes())
    }

    override suspend fun write(repo: GithubRepo, url: HttpUrl, record: GithubPublicCacheRecord) = ioUnit {
        if (record.body.length > MAX_BYTES) return@ioUnit
        val bytes = record.encode()
        if (bytes.size > MAX_BYTES) return@ioUnit
        check(dir.isDirectory || dir.mkdirs())
        val target = path(repo, url)
        val temp = File(dir, target.name + ".tmp")
        files(tempFiles = true).forEach { it.delete() }
        try {
            FileOutputStream(temp).use {
                it.write(bytes)
                it.fd.sync()
            }
            // Sibling paths on the same Android app-private filesystem replace atomically.
            if (!temp.renameTo(target)) return@ioUnit
        } finally {
            if (temp.exists()) temp.delete()
        }
        files().filter { it != target }.sortedByDescending(File::lastModified)
            .drop(MAX_FILES - 1).forEach { it.delete() }
    }

    override suspend fun purge(repo: GithubRepo) = ioUnit {
        val prefix = key(repo.fullName.lowercase()) + "-"
        (files() + files(tempFiles = true)).filter { it.name.startsWith(prefix) }.forEach { it.delete() }
    }

    override suspend fun clear() = ioUnit { (files() + files(tempFiles = true)).forEach { it.delete() } }

    private fun files(tempFiles: Boolean = false): List<File> {
        val name = Regex("[a-f0-9]{64}-[a-f0-9]{64}[.]json" + if (tempFiles) "[.]tmp" else "")
        return dir.listFiles { file -> file.isFile && name.matches(file.name) }.orEmpty().toList()
    }
    private fun path(repo: GithubRepo, url: HttpUrl): File =
        File(dir, key(repo.fullName.lowercase()) + "-" + key(url.toString().lowercasePathRepo()) + ".json")
    private fun String.lowercasePathRepo(): String {
        // GitHub treats owner/repo case-insensitively, but refs and query values may be case-sensitive.
        val match = Regex("^(https://api[.]github[.]com/repos/)([^/]+/[^/?]+)(.*)$").matchEntire(this) ?: return this
        return match.groupValues[1] + match.groupValues[2].lowercase() + match.groupValues[3]
    }
    private fun key(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray())
        .joinToString("") { "%02x".format(it) }

    private suspend fun <T> io(block: () -> T): T? = withContext(Dispatchers.IO) {
        synchronized(lock) { runCatching(block).getOrNull() }
    }
    private suspend fun ioUnit(block: () -> Unit) { io(block) }

    companion object {
        private const val MAX_FILES = 30
        private const val MAX_BYTES = 192_000
        private val lock = Any()
    }
}

internal class GithubPublicReadCache(
    private val api: GithubApi,
    private val disk: GithubPublicDisk,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun repository(repo: GithubRepo, url: HttpUrl, token: String?): GithubCachedRead<JSONObject> {
        val canonicalUrl = GithubUrls.api("repos", repo.owner, repo.name)
        if (url != canonicalUrl) return GithubCachedRead(api.json(url, token))
        if (token != null) {
            val value = api.json(url, token)
            val matches = value.optString("full_name").equals(repo.fullName, true)
            if (matches && (value.opt("private") == true || value.optString("visibility") in setOf("internal", "private"))) {
                disk.purge(repo)
            }
            return GithubCachedRead(value)
        }
        return get(repo, url, null, { body, _ -> JSONObject(body) }) { GithubPublicScope.from(repo, it) != null }
    }

    suspend fun json(url: HttpUrl, token: String?, scope: GithubPublicScope?): GithubCachedRead<JSONObject> =
        if (token != null || scope?.permits(url) != true) GithubCachedRead(api.json(url, token))
        else get(scope.repo, url, scope, { body, _ -> JSONObject(body) }) { true }

    suspend fun page(url: HttpUrl, token: String?, scope: GithubPublicScope?, envelope: String?): GithubCachedRead<GithubPage> =
        if (token != null || scope?.permits(url) != true) GithubCachedRead(api.page(url, token, envelope))
        else get(scope.repo, url, scope, { body, link ->
            val items = if (envelope == null) JSONArray(body).objects() else JSONObject(body).getJSONArray(envelope).objects()
            GithubPage(items, GithubUrls.next(link, url)?.takeIf(scope::permits))
        }) { true }

    private suspend fun <T> get(
        repo: GithubRepo, url: HttpUrl, scope: GithubPublicScope?,
        decode: (String, String?) -> T, usable: (T) -> Boolean,
    ): GithubCachedRead<T> {
        val cached = disk.read(repo, url)?.takeIf {
            val age = now() - it.checkedAt
            it.repositoryId == scope?.repositoryId && it.checkedAt > 0 && age in 0..MAX_AGE
        }
        val response = try { api.publicCacheGet(url, cached?.etag) }
        catch (failure: IOException) {
            val unavailable = failure is SocketException || failure is UnknownHostException || failure is SocketTimeoutException ||
                (failure is GithubFailure && failure.status in setOf(502, 503, 504))
            if (!unavailable) {
                if (failure is GithubFailure && failure.status in setOf(301, 302, 401, 403, 404, 410)) disk.purge(repo)
                throw failure
            }
            val restored = cached?.let { runCatching { decode(it.body, it.link) }.getOrNull() }?.takeIf(usable)
            if (restored != null) return GithubCachedRead(restored, GithubReadMark(cached.checkedAt, offline = true))
            throw failure
        }
        val checked = now()
        val current = if (response.notModified) checkNotNull(cached).copy(checkedAt = checked) else
            GithubPublicCacheRecord(response.body, response.link, response.etag, checked, scope?.repositoryId)
        val value = decode(current.body, current.link)
        if (!usable(value)) {
            if (scope == null) disk.purge(repo)
            throw GithubFailure(403, "Esta consulta só pode salvar repositórios públicos.")
        }
        disk.write(repo, url, current)
        return GithubCachedRead(value, GithubReadMark(checked, offline = false))
    }

    companion object { private const val MAX_AGE: Long = 7 * 24 * 60 * 60 * 1000L }
}
