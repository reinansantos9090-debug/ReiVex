package com.reivex.browser.github

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.net.UnknownHostException

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class ReiVexGithubPublicReadCacheTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun diskCapsSizeAndEntriesAndClearsCopies() = runBlocking {
        val dir = files.newFolder()
        val disk = GithubPublicCacheDisk(dir)
        val old = GithubPublicCacheRecord("[]", null, null, 123, 101)
        val big = branches.newBuilder().setQueryParameter("page", "500").build()
        disk.write(repo, big, old.copy(body = "x".repeat(192_001)))
        assertNull(disk.read(repo, big))
        for (page in 1..34) {
            val target = branches.newBuilder().setQueryParameter("page", page.toString()).build()
            disk.write(repo, target, old)
        }
        assertEquals(30, dir.listFiles()?.size)
        disk.write(repo, repository, old)
        val mixedCase = GithubUrls.api("repos", "Owner", "Project")
        assertEquals(old, disk.read(GithubRepo("Owner", "Project"), mixedCase))
        disk.purge(repo)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    private class Disk : GithubPublicDisk {
        val values = mutableMapOf<Pair<GithubRepo, HttpUrl>, GithubPublicCacheRecord>()
        override suspend fun read(repo: GithubRepo, url: HttpUrl) = values[repo to url]
        override suspend fun write(repo: GithubRepo, url: HttpUrl, record: GithubPublicCacheRecord) {
            values[repo to url] = record
        }
        override suspend fun purge(repo: GithubRepo) { values.keys.removeAll { it.first == repo } }
        override suspend fun clear() { values.clear() }
    }

    private val repo = GithubRepo("owner", "project")
    private val repository = GithubUrls.api("repos", repo.owner, repo.name)
    private val branches = GithubUrls.api("repos", repo.owner, repo.name, "branches")
    private val scope = GithubPublicScope(repo, 101)
    private val publicBody = """{"id":101,"full_name":"owner/project","visibility":"public","private":false}"""
    private val privateBody = """{"id":101,"full_name":"owner/project","visibility":"private","private":true}"""
    private fun reply(request: Request, code: Int, body: String = "", tag: String? = null, link: String? = null) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .body(body.toResponseBody()).apply {
                tag?.let { header("ETag", it) }
                link?.let { header("Link", it) }
            }.build()

    @Test fun revalidatesPublicRepositoryAndDatesPreviousCopyWhenOffline() = runBlocking {
        val disk = Disk()
        var time = 1000L
        var round = 0
        val api = GithubApi(OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertNull(req.header("Authorization"))
            when (++round) {
                1 -> reply(req, 200, publicBody, "\"abc\"")
                2 -> {
                    assertEquals("\"abc\"", req.header("If-None-Match"))
                    reply(req, 304)
                }
                else -> throw UnknownHostException("offline")
            }
        })
        val cache = GithubPublicReadCache(api, disk) { time }
        assertEquals(GithubReadMark(1000, false), cache.repository(repo, repository, null).mark)
        time = 2000
        assertEquals(GithubReadMark(2000, false), cache.repository(repo, repository, null).mark)
        time = 3000
        assertEquals(GithubReadMark(2000, true), cache.repository(repo, repository, null).mark)
        time += 8 * 24 * 60 * 60 * 1000L
        assertTrue(runCatching { cache.repository(repo, repository, null) }.exceptionOrNull() is UnknownHostException)
    }

    @Test fun authenticatedResponsesDoNotEnterPublicCacheAndKnownVisibilityChangePurges() = runBlocking {
        val disk = Disk()
        disk.values[repo to branches] = GithubPublicCacheRecord("[]", null, null, 1000, 101)
        val api = GithubApi(OkHttpClient.Builder().addInterceptor {
            assertEquals("Bearer temporary", it.request().header("Authorization"))
            assertNull(it.request().header("If-None-Match"))
            reply(it.request(), 200, if (it.request().url == branches) """[{"name":"private"}]""" else privateBody)
        })
        val cache = GithubPublicReadCache(api, disk) { 2000 }
        assertNull(cache.page(branches, "temporary", scope, null).mark)
        assertEquals("[]", disk.values[repo to branches]?.body)
        assertNull(cache.repository(repo, repository, "temporary").mark)
        assertTrue(disk.values.isEmpty())
    }

    @Test fun missingOnlineRepositoryPurgesPreviouslyPublicCopiesWithoutShowingThem() = runBlocking {
        val disk = Disk()
        disk.values[repo to repository] = GithubPublicCacheRecord(publicBody, null, null, 1000)
        val api = GithubApi(OkHttpClient.Builder().addInterceptor { reply(it.request(), 404) })
        val cache = GithubPublicReadCache(api, disk) { 2000 }
        val failure = runCatching { cache.repository(repo, repository, null) }.exceptionOrNull()
        assertEquals(404, (failure as? GithubFailure)?.status)
        assertTrue(disk.values.isEmpty())
    }

    @Test fun cachedPagesMatchRepositoryIdAndIgnoreOtherRepositoryPagination() = runBlocking {
        val disk = Disk()
        var offline = false
        val api = GithubApi(OkHttpClient.Builder().addInterceptor {
            if (offline) throw UnknownHostException("offline")
            reply(it.request(), 200, """[{"name":"main"}]""",
                link = """<https://api.github.com/repositories/102/branches?page=2>; rel="next"""")
        })
        val cache = GithubPublicReadCache(api, disk) { 2000 }
        assertNull(cache.page(branches, null, scope, null).value.next)
        offline = true
        assertEquals("main", cache.page(branches, null, scope, null).value.items.single().getString("name"))
        assertTrue(runCatching { cache.page(branches, null, scope.copy(repositoryId = 102), null) }
            .exceptionOrNull() is UnknownHostException)
        assertTrue(scope.permits("https://api.github.com/repositories/101/branches?page=2".toHttpUrl()))
        assertFalse(scope.permits("https://api.github.com/repositories/101/actions/runs".toHttpUrl()))
        assertFalse(scope.permits("https://api.github.com/repos/owner/project/contents/key".toHttpUrl()))
        assertFalse(scope.permits("https://api.github.com/repos/owner/project/branches?token=nope".toHttpUrl()))
    }

    @Test fun excludesNonPublicMetadataAndRestoresSavedCompareWithDate() = runBlocking {
        val disk = Disk()
        val compare = GithubUrls.api("repos", "owner", "project", "compare", "main...test")
        var offline = false
        val api = GithubApi(OkHttpClient.Builder().addInterceptor {
            if (offline) throw UnknownHostException("offline")
            val req = it.request()
            reply(req, 200, if (req.url == compare) """{"total_commits":1}""" else privateBody)
        })
        val cache = GithubPublicReadCache(api, disk) { 2000 }
        assertTrue(runCatching { cache.repository(repo, repository, null) }.exceptionOrNull() is GithubFailure)
        assertTrue(disk.values.isEmpty())
        assertEquals(1, cache.json(compare, null, scope).value.getInt("total_commits"))
        offline = true
        assertEquals(GithubReadMark(2000, true), cache.json(compare, null, scope).mark)
    }
}
