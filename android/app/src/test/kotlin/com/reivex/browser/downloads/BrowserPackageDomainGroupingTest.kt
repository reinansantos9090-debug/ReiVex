package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPackageDomainGroupingTest {
    private val page = "https://page.example.test/review"

    private fun candidate(url: String, size: Long? = null) =
        BrowserMediaPackagePolicy.Candidate(url, page, "file", size)

    @Test fun keepsEveryExactRowAndTheGivenSortWithinHosts() {
        val first = candidate("https://download.example.test/first.apk?token=A%2Bb", 200)
        val second = candidate("https://a.example.test/third.apk", 100)
        val another = candidate("https://DOWNLOAD.example.test.:443/first.apk?token=B#clip", 80)
        val subdomain = candidate("https://fast.download.example.test/fourth.apk", 90)
        val other = candidate("http://a.example.test/next.apk", 60)
        val input = listOf(first, second, subdomain, another, other)
        val groups = BrowserPackageDomainGrouping.group(input)
        assertEquals(listOf("download.example.test", "a.example.test", "fast.download.example.test"), groups.map { it.host })
        assertEquals(listOf(first, another), groups.first().candidates)
        assertEquals(listOf(second, other), groups[1].candidates)
        assertSame(another, groups.first().candidates.last())
        assertEquals(input.map { it.url }.toSet(), groups.flatMap { it.candidates }.map { it.url }.toSet())
        assertFalse(groups.any { "token" in it.headerKey || "first.apk" in it.headerKey })
    }

    @Test fun givesUnclassifiedRowsOneStableHeader() {
        val first = candidate("https://[2001:db8::1]/one.apk")
        val known = candidate("https://known.example.test/two.apk")
        val another = candidate("unparseable", 50)
        val groups = BrowserPackageDomainGrouping.group(listOf(first, known, another))
        assertEquals(listOf(null, "known.example.test"), groups.map { it.host })
        assertEquals(listOf(first, another), groups.first().candidates)
        assertEquals(groups.map { it.headerKey }.size, groups.map { it.headerKey }.toSet().size)
        assertTrue(groups.flatMap { it.candidates }.none { row -> groups.any { it.headerKey == row.url } })
        assertTrue(BrowserPackageDomainGrouping.group(emptyList()).isEmpty())
    }

    @Test fun appendingAndFilteringDoNotChangeExistingIdentityOrVisibleSelection() {
        val first = candidate("https://site.example.test/one.apk")
        val second = candidate("https://other.example.test/two.apk")
        val nextPage = candidate("https://site.example.test/three.apk")
        val earlier = BrowserPackageDomainGrouping.group(listOf(first, second))
        val latest = BrowserPackageDomainGrouping.group(listOf(first, second, nextPage))
        assertEquals(earlier.map { it.headerKey }, latest.map { it.headerKey })
        assertEquals(listOf(first, nextPage), latest.first().candidates)
        val filtered = listOf(second, nextPage)
        val visible = BrowserPackageDomainGrouping.group(filtered).flatMap { it.candidates }
        assertEquals(earlier[1].headerKey, BrowserPackageDomainGrouping.group(filtered).first().headerKey)
        assertEquals(
            BrowserMediaPackagePolicy.invertVisible(setOf(first.url, second.url), filtered),
            BrowserMediaPackagePolicy.invertVisible(setOf(first.url, second.url), visible),
        )
        assertEquals(setOf(first.url, nextPage.url), BrowserMediaPackagePolicy.invertVisible(setOf(first.url, second.url), visible))
    }
}
