package com.reivex.browser.downloads

import com.reivex.browser.downloads.BrowserPackageAdvancedFilters.Order
import com.reivex.browser.downloads.BrowserPackageAdvancedFilters.SizeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPackageDomainProjectionTest {
    private fun item(url: String) = BrowserMediaPackagePolicy.Candidate(url, "https://page.example.test/", "file")

    private fun filters(domain: String = "", includeSubdomains: Boolean = false) =
        BrowserPackageAdvancedFilters.parse("", domain, includeSubdomains, "", "", SizeUnit.MB)

    private fun host(raw: String) = BrowserPackageAdvancedFilters.host(raw)

    @Test fun computesOneDomainKeyPerRowAndRetainsComparatorOrder() {
        val input = (0 until 512).map { index ->
            val host = "cdn" + ((index * 13) % 11)
            item("https://$host.example.test/media-$index.mp4?sig=synthetic%2B$index")
        }.toMutableList().apply {
            add(17, item("https://[2001:db8::1]/unknown-first.mp4"))
            add(27, item("https://CDN1.EXAMPLE.TEST./case-insensitive.mp4"))
            add(45, item("https://[2001:db8::2]/unknown-second.mp4"))
        }
        val oldComparator = compareBy<BrowserMediaPackagePolicy.Candidate, String?>(nullsLast(String.CASE_INSENSITIVE_ORDER)) {
            host(it.url)
        }
        val expected = input.sortedWith(oldComparator)
        val count = mutableMapOf<String, Int>()
        val result = BrowserPackageAdvancedFilters.visibleWithHostResolver(
            input, filters(), Order.DOMAIN, { error("Domain sorting must not parse filenames") },
        ) {
            count[it] = (count[it] ?: 0) + 1
            host(it)
        }
        assertEquals(expected, result)
        assertEquals(input.size, count.size)
        assertTrue(count.values.all { it == 1 })
        assertSame(input[17], result[result.lastIndex - 1])
        assertSame(input[45], result.last())
    }

    @Test fun reusesHostBetweenFilteringAndSortingWithoutRelaxingSubdomainBoundary() {
        val wrongSuffix = item("https://evilexample.test/wrong.mp4")
        val subdomain = item("https://cdn.example.test/mirror.mp4")
        val domain = item("https://EXAMPLE.TEST./file.mp4")
        val rows = listOf(wrongSuffix, domain, subdomain)
        val count = mutableMapOf<String, Int>()
        val result = BrowserPackageAdvancedFilters.visibleWithHostResolver(
            rows, filters("example.test", includeSubdomains = true), Order.DOMAIN, { error("No file filters") },
        ) {
            count[it] = (count[it] ?: 0) + 1
            host(it)
        }
        assertEquals(listOf(subdomain, domain), result)
        assertEquals(rows.associate { it.url to 1 }, count)
    }

    @Test fun hostnameKeysAreNotReusedByAnotherProjectionAndDefaultDoesNotResolveDomains() {
        val one = item("https://one.example.test/one")
        val two = item("https://two.example.test/two")
        val rows = listOf(one, two)
        assertSame(rows, BrowserPackageAdvancedFilters.visibleWithHostResolver(
            rows, filters(), Order.DETECTED, { error("No file filters") },
        ) { error("Default order should not compute a host") })
        fun project(host: (String) -> String?) = BrowserPackageAdvancedFilters.visibleWithHostResolver(
            rows, filters(), Order.DOMAIN, { error("No file filters") }, host,
        )
        assertEquals(listOf(two, one), project { if (it == one.url) null else "a.example.test" })
        assertEquals(listOf(one, two), project { if (it == one.url) "a.example.test" else null })
    }
}
