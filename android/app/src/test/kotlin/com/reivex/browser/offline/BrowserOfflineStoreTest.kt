package com.reivex.browser.offline

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BrowserOfflineStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun importsCollectionAsIndependentCopiesAndPreservesCurrentPages() {
        val source = BrowserOfflineStore(temp.root, "source")
        val target = BrowserOfflineStore(temp.root, "target")
        val chosen = source.finishLocalNormalPage(
            source.reserve().apply { writeText(article("Backup article")) },
            "Saved", "example.test", "https://example.test/saved", true,
        )
        source.updateDetails(chosen.id, "Work", listOf("notes"), "Keep this")
        source.setRead(chosen.id, true)
        source.finish(source.reserve().apply { writeText(article("Unselected")) }, "Other", "example.test", true)
        val old = target.finish(target.reserve().apply { writeText(article("Existing")) }, "Existing", "example.test", true)
        val staging = temp.newFolder("collection")
        val zip = File(staging, "pages.zip")
        source.exportCollection("Work", zip, staging)
        val bundle = OfflinePackageCodec.decode(zip, temp.newFolder("decoded"))
        assertEquals(1, target.importPages(bundle))
        val imported = target.list().single { it.id != old.id }
        assertNotEquals(chosen.id, imported.id)
        assertEquals("Work", imported.collection)
        assertEquals(listOf("notes"), imported.tags)
        assertEquals("Keep this", imported.notes)
        assertTrue(imported.isArticle)
        assertTrue(imported.isRead)
        assertNull(imported.sourceUrl)
        assertNull(imported.lineageId)
        assertNull(imported.parentId)
        assertEquals(source.file(chosen.id)?.readText(), target.file(imported.id)?.readText())
        assertTrue(target.file(old.id)?.isFile == true)
        assertNull(source.file(imported.id))
    }

    private fun captureVersion(store: BrowserOfflineStore, parent: OfflinePage, title: String): OfflinePage =
        store.finishTopLevelVersion(
            store.reserve().apply { writeText(title) }, parent.id, title,
            "https://example.test/article", false, userConfirmed = true, topLevelCaptureSucceeded = true,
        )

    private fun captureRoot(store: BrowserOfflineStore): OfflinePage = store.finishLocalNormalPage(
        store.reserve().apply { writeText("A") }, "A", "example.test", "https://example.test/article",
    )

    @Test fun versionedCollectionRetainsLinksAndEverySnapshotOnIndependentImports() {
        val source = BrowserOfflineStore(temp.root, "source")
        val target = BrowserOfflineStore(temp.root, "target")
        val a = captureRoot(source)
        val b = captureVersion(source, a, "B")
        val c = captureVersion(source, b, "C")
        assertTrue(source.updateDetails(c.id, "Salvos", emptyList(), "", listOf("Research")))
        val stage = temp.newFolder("export")
        val zip = File(stage, "pages.zip")
        source.exportCollection(null, zip, stage)
        val bundle = OfflinePackageCodec.decode(zip, temp.newFolder("decoded"))

        val firstIds = mutableSetOf<String>()
        repeat(2) {
            assertEquals(3, target.importPages(bundle))
            val imported = target.list().filter { it.id !in firstIds }.associateBy(OfflinePage::title)
            assertEquals(setOf("A", "B", "C"), imported.keys)
            val aa = imported.getValue("A")
            val bb = imported.getValue("B")
            val cc = imported.getValue("C")
            assertNull(aa.parentId)
            assertEquals(aa.id, bb.parentId)
            assertEquals(bb.id, cc.parentId)
            assertEquals(1, imported.values.map(OfflinePage::lineageId).distinct().size)
            assertTrue(imported.values.any { it.id == cc.lineageId })
            assertEquals(listOf("Research"), cc.folderComponents)
            imported.values.forEach { page ->
                assertFalse(page.id in listOf(a.id, b.id, c.id))
                assertNull(page.sourceUrl)
                assertEquals(page.title, target.file(page.id)!!.readText())
                assertNull(source.file(page.id))
                assertNull(BrowserOfflineStore(temp.root, "different").file(page.id))
            }
            firstIds.addAll(imported.values.map(OfflinePage::id))
        }
        assertEquals(6, target.list().size)
        assertEquals(2, target.list().map(OfflinePage::lineageId).distinct().size)
    }

    @Test fun partialCollectionKeepsLineageWithoutInventingAnUnexportedParent() {
        val source = BrowserOfflineStore(temp.root, "source")
        val a = captureRoot(source)
        val b = captureVersion(source, a, "B")
        val c = captureVersion(source, b, "C")
        assertTrue(source.updateDetails(a.id, "Selected", emptyList(), ""))
        assertTrue(source.updateDetails(c.id, "Selected", emptyList(), ""))
        val staging = temp.newFolder("selected")
        val zip = File(staging, "pages.zip")
        source.exportCollection("Selected", zip, staging)
        val target = BrowserOfflineStore(temp.root, "target")
        assertEquals(2, target.importPages(OfflinePackageCodec.decode(zip, temp.newFolder("decoded"))))
        val imported = target.list()
        assertEquals(setOf("A", "C"), imported.map(OfflinePage::title).toSet())
        assertTrue(imported.all { it.parentId == null })
        assertNotNull(imported.first().lineageId)
        assertEquals(imported.first().lineageId, imported.last().lineageId)
    }

    @Test fun recaptureAfterDeletingRootKeepsTheStableLineage() {
        val store = BrowserOfflineStore(temp.root, "source")
        val a = captureRoot(store)
        val b = captureVersion(store, a, "B")
        val c = captureVersion(store, b, "C")
        assertTrue(store.delete(a.id))
        val d = captureVersion(store, c, "D")
        assertEquals(c.id, d.parentId)
        assertEquals(setOf(a.id), store.list().map(OfflinePage::lineageId).toSet())
        assertEquals(setOf(b.id, c.id, d.id), store.list().map(OfflinePage::id).toSet())
    }

    @Test fun failedImportRollsBackOnlyItsOwnCopies() {
        val store = BrowserOfflineStore(temp.root, "keep")
        val old = store.finish(store.reserve().apply { writeText(article("Keep")) }, "Keep", "example.test")
        val dir = temp.newFolder("broken-import")
        val good = File(dir, "good.mhtml").apply { writeText(article("Valid")) }
        val broken = File(dir, "missing.mhtml")
        val one = OfflinePackageCodec.ImportedPage("Test", "example.test", 123, "Saved", emptyList(),
            "", false, true, good, good.length(), "unused")
        val two = one.copy(archive = broken)
        val bundle = OfflinePackageCodec.DecodedPackage(listOf(one, two), one.bytes + two.bytes)
        assertThrows(java.io.IOException::class.java) { store.importPages(bundle) }
        assertEquals(listOf(old), store.list())
        assertEquals(setOf("${old.id}.mhtml", "${old.id}.json"), File(temp.root, profileDir("keep")).list()!!.toSet())
    }

    @Test fun storesOnlySafeLabelsAndKeepsSnapshotsSeparateByProfile() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        val part = a.reserve().apply { writeText("local snapshot contents") }
        val page = a.finish(part, "Título\n \u202eseparado", "example.test")
        assertEquals("Título separado", page.title)
        assertFalse(part.exists())
        assertEquals(listOf(page), BrowserOfflineStore(temp.root, "default").list())
        assertEquals("local snapshot contents", a.file(page.id)?.readText())
        assertTrue(b.list().isEmpty())
        assertNull(b.file(page.id))
        assertEquals("", b.searchText(page.id))
        assertNull(a.file("../${page.id}"))
        assertTrue(a.delete(page.id))
        assertNull(a.file(page.id))
        assertTrue(a.list().isEmpty())
        assertFalse(File(temp.root, "${profileDir("default")}/${page.id}.search.json").exists())
    }

    @Test fun maxSnapshotSizeDoesNotPersistAnArchive() {
        val a = BrowserOfflineStore(temp.root, "default")
        val part = a.reserve()
        RandomAccessFile(part, "rw").use { it.setLength(BrowserOfflineStore.MAX_PAGE + 1L) }
        assertThrows(OfflineLimitException::class.java) { a.finish(part, "Título", "example.test") }
        assertTrue(a.list().isEmpty())
    }

    @Test fun profileCeilingCountsExistingDataAndNeverDeletesWhenReduced() {
        val store = BrowserOfflineStore(temp.root, "quota")
        val existing = store.reserve()
        RandomAccessFile(existing, "rw").use { it.setLength(9L * 1024 * 1024) }
        val old = store.finish(existing, "Existing", "example.test")
        assertEquals(200L * 1024 * 1024, store.usage().ceilingBytes)
        assertEquals(9L * 1024 * 1024, store.usage().usedBytes)
        assertTrue(store.setStorageCeiling(10L * 1024 * 1024))
        val tooLarge = store.reserve()
        RandomAccessFile(tooLarge, "rw").use { it.setLength(2L * 1024 * 1024) }
        assertThrows(OfflineLimitException::class.java) { store.finish(tooLarge, "New", "example.test") }
        assertTrue(store.file(old.id)?.isFile == true)
        val reopened = BrowserOfflineStore(temp.root, "quota")
        assertEquals(1, reopened.usage().pageCount)
        assertEquals(10L * 1024 * 1024, reopened.usage().ceilingBytes)
        assertFalse(reopened.setStorageCeiling(201L * 1024 * 1024))
        assertEquals(200L * 1024 * 1024, BrowserOfflineStore.STORAGE_CEILING_OPTIONS.max())
    }

    @Test fun usageIncludesPriorMetadataAndStaysScopedToItsExactProfile() {
        val store = BrowserOfflineStore(temp.root, "existing")
        val page = store.finish(store.reserve().apply { writeText("legacy bytes") }, "Old", "example.test")
        val metadata = File(temp.root, "${profileDir("existing")}/${page.id}.json")
        metadata.writeText(JSONObject().put("title", "Old").put("site", "example.test")
            .put("savedAt", page.savedAt).toString())
        assertEquals(1, BrowserOfflineStore(temp.root, "existing").usage().pageCount)
        assertEquals("legacy bytes".length.toLong(), store.usage().usedBytes)
        assertEquals(0, BrowserOfflineStore(temp.root, "existing ").usage().pageCount)
    }

    @Test fun duplicateArticleMatchingUsesVisibleTextOnlyAndNeverMixesProfiles() {
        val a = BrowserOfflineStore(temp.root, "articles")
        val b = BrowserOfflineStore(temp.root, "other-articles")
        val body = "A long article body with enough visible words to make a stable content match across saved copies. ".repeat(4)
        val first = a.finish(a.reserve().apply {
            writeText(article("$body https://first.example/private token=private-one"))
        }, "First title", "one.example", isArticle = true)
        val second = a.finish(a.reserve().apply {
            writeText(article("$body https://second.example/private password=private-two"))
        }, "Second title", "two.example", isArticle = true)
        val full = a.finish(a.reserve().apply { writeText(article(body)) }, "Full page", "three.example")
        b.finish(b.reserve().apply { writeText(article(body)) }, "Other profile", "four.example", isArticle = true)
        val inFirstProfile = a.scanDuplicatePages()
        assertEquals(setOf(first.id, second.id, full.id), inFirstProfile.groups.single().map { it.id }.toSet())
        assertEquals(3, inFirstProfile.comparableCount)
        assertEquals(0, inFirstProfile.unavailableCount)
        val inOtherProfile = b.scanDuplicatePages()
        assertTrue(inOtherProfile.groups.isEmpty())
        assertEquals(1, inOtherProfile.comparableCount)
        assertEquals(0, inOtherProfile.unavailableCount)
        val metadata = File(temp.root, "${profileDir("articles")}/${first.id}.json").readText()
        assertFalse(metadata.contains("fingerprint", ignoreCase = true))
        assertFalse(metadata.contains("https://", ignoreCase = true))
        assertEquals(3, a.usage().pageCount)
    }

    @Test fun duplicateScanReturnsAllTwentyFiveGroupsAtTheProfileLimitWithoutChangingFiles() {
        val profile = "full-duplicate-scan"
        val store = BrowserOfflineStore(temp.root, profile)
        val expected = (1..25).map { number ->
            val body = "Page $number has a deliberately distinct lead and enough words to be compared. ".repeat(3)
            (1..2).map { copy ->
                store.finish(store.reserve().apply { writeText(article(body)) }, "Page $number, copy $copy", "example.test").id
            }.toSet()
        }.toSet()
        val dir = File(temp.root, profileDir(profile))
        fun snapshot() = dir.listFiles()!!.associate { it.name to it.readText() }
        val before = snapshot()
        var visited = 0
        val result = store.scanDuplicatePages { visited++ }
        assertEquals(50, visited)
        assertEquals(50, result.comparableCount)
        assertEquals(0, result.unavailableCount)
        assertEquals(25, result.groups.size)
        assertEquals(expected, result.groups.map { group -> group.map { it.id }.toSet() }.toSet())
        assertEquals(before, snapshot())
    }

    @Test fun duplicateScanDistinguishesShortAndUnextractablePagesFromComparablePagesWithoutMatches() {
        val store = BrowserOfflineStore(temp.root, "duplicate-scan-coverage")
        repeat(2) { copy ->
            store.finish(store.reserve().apply { writeText(article("Too short")) }, "Short $copy", "example.test")
            store.finish(store.reserve().apply { writeText("Malformed archive, no MIME/HTML") }, "Invalid $copy", "example.test")
        }
        val noComparablePages = store.scanDuplicatePages()
        assertTrue(noComparablePages.groups.isEmpty())
        assertEquals(0, noComparablePages.comparableCount)
        assertEquals(4, noComparablePages.unavailableCount)

        val visible = "A readable page with enough text to compare, but without any matching saved copy. ".repeat(2)
        store.finish(store.reserve().apply { writeText(article(visible)) }, "Comparable", "example.test")
        val partialCoverage = store.scanDuplicatePages()
        assertTrue(partialCoverage.groups.isEmpty())
        assertEquals(1, partialCoverage.comparableCount)
        assertEquals(4, partialCoverage.unavailableCount)
    }

    @Test fun recognizesPreQuotaOfflineArticleArchivesWithoutChangingTheirMetadata() {
        val store = BrowserOfflineStore(temp.root, "old-articles")
        val body = "Previously saved article content remains available and can be compared safely. ".repeat(4)
        val oldArchive = article(body).replace("MIME-Version: 1.0", "MIME-Version: 1.0\nSnapshot-Content-Location: $LEGACY_ARTICLE_LOCATION")
        val first = store.finish(store.reserve().apply { writeText(oldArchive) }, "Old one", "one.example")
        val second = store.finish(store.reserve().apply { writeText(oldArchive) }, "Old two", "two.example")
        listOf(first, second).forEach { page ->
            File(temp.root, "${profileDir("old-articles")}/${page.id}.json").writeText(
                JSONObject().put("title", page.title).put("site", page.site).put("savedAt", page.savedAt).toString(),
            )
        }
        assertTrue(store.list().all { it.isArticle })
        assertEquals(2, store.possibleDuplicatePages().single().size)
        assertTrue(store.list().all { !File(temp.root, "${profileDir("old-articles")}/${it.id}.json")
            .readText().contains("isArticle") })
    }

    @Test fun siteLabelNeverIncludesUserInfoQueriesFragmentsOrInternalSchemes() {
        assertEquals("example.test", offlineSite("https://example.test/path?token=123#private"))
        assertNull(offlineSite("https://user:pw@example.test/path"))
        assertNull(offlineSite("file:///tmp/archive.html"))
        assertNull(offlineSite("data:text/html,secret"))
        assertNull(offlineSite("javascript:alert(1)"))
    }

    @Test fun clearingOneWorkspaceDoesNotDeleteTheOtherWorkspace() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        a.finish(a.reserve().apply { writeText("a") }, "A", "example.test")
        b.finish(b.reserve().apply { writeText("b") }, "B", "example.test")
        a.searchText(a.list().single().id)
        assertTrue(a.clear())
        assertTrue(a.list().isEmpty())
        assertEquals("B", b.list().single().title)
    }

    @Test fun buildsProfileLocalSearchCacheAndPersistsMetadataUpdates() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        val archive = """MIME-Version: 1.0
Content-Type: multipart/related; boundary="bound"

--bound
Content-Type: text/html; charset=UTF-8

<html><body><h1>Crème Brûlée</h1><p>Hidden saved-page phrase.</p></body></html>
--bound--
"""
        val page = a.finish(a.reserve().apply { writeText(archive) }, "Recipe", "example.test")
        assertTrue(OfflineSearchText.matches(a.searchText(page.id), "creme brulee"))
        assertTrue(OfflineSearchText.matches(a.searchText(page.id), "saved-page phrase"))
        assertEquals("", b.searchText(page.id))

        assertTrue(a.updateDetails(page.id, "Recipes", listOf("dessert", "café"), "Bake slowly"))
        assertTrue(a.setRead(page.id, true))
        val loaded = BrowserOfflineStore(temp.root, "default").list().single()
        assertEquals("Recipes", loaded.collection)
        assertEquals(listOf("dessert", "café"), loaded.tags)
        assertEquals("Bake slowly", loaded.notes)
        assertTrue(loaded.isRead)
        assertFalse(BrowserOfflineStore(temp.root, "work").list().any { it.id == page.id })

        assertTrue(a.delete(page.id))
        assertEquals("", a.searchText(page.id))
        assertNull(a.file(page.id))
    }

    @Test fun readsLegacyMetadataWithSafeDefaultsAndWritesItBackWithoutDroppingExistingFields() {
        val store = BrowserOfflineStore(temp.root, "legacy")
        val page = store.finish(store.reserve().apply { writeText("old mhtml") }, "Old", "old.example")
        val metadata = File(temp.root, "${profileDir("legacy")}/${page.id}.json")
        metadata.writeText(JSONObject().put("title", "Old").put("site", "old.example")
            .put("savedAt", page.savedAt).put("legacyField", "keep").toString())
        val old = store.list().single()
        assertEquals("Salvos", old.collection)
        assertTrue(old.tags.isEmpty())
        assertEquals("", old.notes)
        assertFalse(old.isRead)
        assertTrue(store.updateDetails(old.id, "Archive", listOf("one"), "note"))
        val upgraded = JSONObject(metadata.readText())
        assertEquals("keep", upgraded.getString("legacyField"))
        assertEquals("Archive", BrowserOfflineStore(temp.root, "legacy").list().single().collection)
    }

    @Test fun confirmedTopLevelRecaptureCreatesImmutableProfileLocalVersionAndPreservesAnnotations() {
        val store = BrowserOfflineStore(temp.root, "versioned")
        val parent = store.finishLocalNormalPage(
            store.reserve().apply { writeText("original snapshot") },
            "Original", "example.test", "https://Example.test:443/articles/story", isArticle = false,
        )
        assertTrue(store.updateDetails(parent.id, "Research", listOf("saved", "review"), "Keep these notes"))
        assertTrue(store.setRead(parent.id, true))
        val annotatedParent = store.list().single { it.id == parent.id }
        val parentArchive = store.file(parent.id)!!.readBytes()

        val revision = store.finishTopLevelVersion(
            store.reserve().apply { writeText("refreshed top-level snapshot") },
            parentId = parent.id,
            title = "Updated",
            sourceUrl = "https://example.test/articles/story",
            isArticle = false,
            userConfirmed = true,
            topLevelCaptureSucceeded = true,
        )

        assertNotEquals(parent.id, revision.id)
        assertEquals(parent.id, revision.parentId)
        assertEquals(parent.id, revision.lineageId)
        assertEquals("https://example.test/articles/story", revision.sourceUrl)
        assertEquals("Research", revision.collection)
        assertEquals(listOf("saved", "review"), revision.tags)
        assertEquals("Keep these notes", revision.notes)
        assertTrue(revision.isRead)
        assertArrayEquals(parentArchive, store.file(parent.id)!!.readBytes())
        assertEquals("refreshed top-level snapshot", store.file(revision.id)!!.readText())
        assertEquals(2, store.usage().pageCount)

        val reopened = BrowserOfflineStore(temp.root, "versioned")
        assertEquals(revision, reopened.list().first { it.id == revision.id })
        assertEquals(annotatedParent, reopened.list().first { it.id == parent.id })
    }

    @Test fun legacyAndImportedStyleSnapshotsStayUsableButCannotBecomeVersionParents() {
        val store = BrowserOfflineStore(temp.root, "legacy-version")
        val legacy = store.finish(
            store.reserve().apply {
                writeText("MIME-Version: 1.0\nSnapshot-Content-Location: https://example.test/article\nlegacy archive")
            }, "Legacy", "example.test",
        )
        assertNull(legacy.sourceUrl)
        assertTrue(store.file(legacy.id)!!.isFile)
        assertThrows(IllegalArgumentException::class.java) {
            store.finishTopLevelVersion(
                store.reserve().apply { writeText("new copy") }, legacy.id, "Refreshed",
                "https://example.test/article", false, userConfirmed = true, topLevelCaptureSucceeded = true,
            )
        }
        assertEquals(1, store.usage().pageCount)
        assertTrue(store.file(legacy.id)!!.isFile)
    }

    @Test fun versionRejectsMissingParentMismatchFailedCaptureAndMissingConfirmation() {
        val store = BrowserOfflineStore(temp.root, "version-rejections")
        val parent = store.finishLocalNormalPage(
            store.reserve().apply { writeText("parent") }, "Parent", "example.test",
            "https://example.test/article", isArticle = true,
        )
        val foreignParent = BrowserOfflineStore(temp.root, "other-profile").finishLocalNormalPage(
            BrowserOfflineStore(temp.root, "other-profile").reserve().apply { writeText("foreign") },
            "Foreign", "example.test", "https://example.test/article", isArticle = true,
        )
        assertNotEquals(parent.id, foreignParent.id)
        fun attempt(parentId: String, url: String, article: Boolean, confirmed: Boolean = true, captured: Boolean = true) =
            store.finishTopLevelVersion(
                store.reserve().apply { writeText("candidate revision") }, parentId, "Candidate", url,
                article, confirmed, captured,
            )

        assertThrows(IllegalArgumentException::class.java) {
            attempt("0".repeat(32), "https://example.test/article", true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            attempt(foreignParent.id, "https://example.test/article", true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            attempt(parent.id, "https://example.test/other", true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            attempt(parent.id, "https://example.test/article", false)
        }
        assertThrows(IllegalStateException::class.java) {
            attempt(parent.id, "https://example.test/article", true, confirmed = false)
        }
        assertThrows(java.io.IOException::class.java) {
            attempt(parent.id, "https://example.test/article", true, captured = false)
        }
        assertEquals(1, store.usage().pageCount)
        assertTrue(store.file(parent.id)!!.isFile)
    }

    @Test fun sourceUrlIsStoredOnlyThroughValidatedLocalNormalCaptureAndRejectedForCredentialRoutes() {
        val store = BrowserOfflineStore(temp.root, "safe-source")
        val page = store.finishLocalNormalPage(
            store.reserve().apply { writeText("page") }, "Page", "example.test",
        )
        assertNull(page.sourceUrl)
        assertThrows(IllegalArgumentException::class.java) {
            store.finishLocalNormalPage(
                store.reserve().apply { writeText("invalid source") }, "Unsafe", "example.test",
                "https://example.test/docs/start?token=secret",
            )
        }

        listOf(
            "http://example.test/docs/start",
            "https://user:secret@example.test/docs/start",
            "https://example.test/docs/start?",
            "https://example.test/docs/start#fragment",
            "https://example.test/login",
            "https://example.test/%6cogin",
            "https://accounts.example.test/",
            "https://example.test/docs\u0001start",
        ).forEach { assertNull(OfflinePageVersionPolicy.validatedSourceUrl(it)) }
        assertEquals("https://example.test/docs/start", OfflinePageVersionPolicy.validatedSourceUrl("https://EXAMPLE.test:443/docs/start"))
    }

    @Test fun versionConsumesQuotaWithoutDeletingParent() {
        val store = BrowserOfflineStore(temp.root, "version-quota")
        val parentPart = store.reserve()
        RandomAccessFile(parentPart, "rw").use { it.setLength(9L * 1024 * 1024) }
        val parent = store.finishLocalNormalPage(parentPart, "Parent", "example.test", "https://example.test/page")
        assertTrue(store.setStorageCeiling(10L * 1024 * 1024))
        val revisionPart = store.reserve()
        RandomAccessFile(revisionPart, "rw").use { it.setLength(2L * 1024 * 1024) }

        assertThrows(OfflineLimitException::class.java) {
            store.finishTopLevelVersion(
                revisionPart, parent.id, "Refreshed", "https://example.test/page", false,
                userConfirmed = true, topLevelCaptureSucceeded = true,
            )
        }
        assertEquals(1, store.usage().pageCount)
        assertEquals(9L * 1024 * 1024, store.usage().usedBytes)
        assertTrue(store.file(parent.id)!!.isFile)
    }

    @Test fun articleMarksPersistOnlyForTheExactLocalCopy() {
        val workspace = "highlights"
        val store = BrowserOfflineStore(temp.root, workspace)
        val page = store.finishLocalNormalPage(
            store.reserve().apply { writeText(article("First quote then second quote")) },
            "Article", "example.test", "https://example.test/article", true,
        )
        val initial = store.articleMarking(page.id)!!
        val offset = initial.text.indexOf("second")
        val originalArchive = store.file(page.id)!!.readText()
        assertTrue(offset > 0)
        val saved = store.setArticleMark(initial, offset, offset + 6, remove = false)!!
        assertEquals("second", saved.marks.single().snippet)
        assertNull(store.setArticleMark(initial, 0, 5, remove = false))
        assertNull(store.setArticleMark(saved, offset - 1, offset + 2, remove = false))
        assertNull(BrowserOfflineStore(temp.root, "other").articleMarking(page.id))
        assertTrue(store.updateDetails(page.id, "Test", listOf("tag"), "A separate note"))
        val reopened = BrowserOfflineStore(temp.root, workspace).articleMarking(page.id)!!
        assertEquals(saved.marks, reopened.marks)
        val revision = store.finishTopLevelVersion(
            store.reserve().apply { writeText(article("First quote then second quote")) },
            page.id, "Revision", "https://example.test/article", true,
            userConfirmed = true, topLevelCaptureSucceeded = true,
        )
        assertTrue(store.articleMarking(revision.id)!!.marks.isEmpty())
        assertEquals(originalArchive, store.file(page.id)!!.readText())
        val removed = store.setArticleMark(reopened, offset, offset + 6, remove = true)!!
        assertTrue(removed.marks.isEmpty())
        assertEquals("A separate note", store.list().single { it.id == page.id }.notes)
    }

    @Test fun articleMarkingDoesNotShowOrdinarySavedWebPages() {
        val store = BrowserOfflineStore(temp.root, "normal-pages")
        val page = store.finish(store.reserve().apply { writeText(article("Page content")) }, "Page", "example.test")
        assertNull(store.articleMarking(page.id))
    }

    @Test fun collectionExportWithSubfolderRoundTripsWithoutChangingLegacyCollectionName() {
        val source = BrowserOfflineStore(temp.root, "nested-source")
        val target = BrowserOfflineStore(temp.root, "nested-target")
        val page = source.finish(source.reserve().apply { writeText(article("Content")) }, "Page", "example.test", true)
        assertTrue(source.updateDetails(page.id, "Estudo/Trabalho", listOf("tag"), "nota", listOf("Android", "Rede")))
        assertEquals(listOf("Android", "Rede"), source.list().single().folderComponents)
        assertFalse(source.updateDetails(page.id, "Estudo/Trabalho", emptyList(), "", listOf("..")))
        val staging = temp.newFolder("nested-zip")
        val zip = File(staging, "pages.zip")
        source.exportCollection("Estudo/Trabalho", zip, staging)
        val decoded = OfflinePackageCodec.decode(zip, temp.newFolder("nested-decoded"))
        assertEquals(1, target.importPages(decoded))
        val imported = target.list().single()
        assertEquals("Estudo/Trabalho", imported.collection)
        assertEquals(listOf("Android", "Rede"), imported.folderComponents)
        assertEquals(listOf("tag"), imported.tags)
        assertTrue(source.updateDetails(page.id, "Estudo/Trabalho", listOf("tag"), "nota", emptyList()))
        assertTrue(source.list().single().folderComponents.isEmpty())
    }

    private fun profileDir(workspace: String): String =
        MessageDigest.getInstance("SHA-256").digest(workspace.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private fun article(body: String) = """MIME-Version: 1.0
Content-Type: multipart/related; boundary="article"

--article
Content-Type: text/html; charset=UTF-8

<html><head><title>not part of the match</title></head><body><main>$body</main></body></html>
--article--
"""

    companion object {
        private const val LEGACY_ARTICLE_LOCATION = "https://reivex.invalid/offline-article"
    }
}
