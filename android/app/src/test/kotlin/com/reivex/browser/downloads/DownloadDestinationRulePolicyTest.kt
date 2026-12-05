package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadDestinationRulePolicyTest {
    private val default = DownloadDestinationRulePolicy.Destination("current-default", DownloadDestinationRulePolicy.DestinationKind.APP_DEFAULT)
    private val safeFolder = DownloadDestinationRulePolicy.Destination(
        "folder-key-1", DownloadDestinationRulePolicy.DestinationKind.SAF_TREE, writableGrantVerified = true,
    )
    private val revokedFolder = safeFolder.copy(destinationKey = "folder-key-2", writableGrantVerified = false)

    private fun rule(id: String, destination: DownloadDestinationRulePolicy.Destination = safeFolder,
                     host: String? = null, extension: String? = null,
                     min: Long? = null, max: Long? = null) =
        DownloadDestinationRulePolicy.Rule(id, host, extension, min, max, destination)

    @Test fun exactCanonicalHostExtensionAndKnownSizeConstraintsMatchConjunctively() {
        val input = DownloadDestinationRulePolicy.Input("EXAMPLE.test.", "Archive.ZIP", 50)
        val selected = DownloadDestinationRulePolicy.select(input,
            listOf(rule("zip", host = "example.test", extension = ".zip", min = 40, max = 60)), default)
        assertEquals(DownloadDestinationRulePolicy.Source.RULE, selected.source)
        assertEquals("zip", selected.matchedRuleId)
        assertEquals(safeFolder, selected.destination)
    }

    @Test fun unknownSizeCannotSatisfySizeRuleButMayMatchNonSizeRule() {
        val input = DownloadDestinationRulePolicy.Input("example.test", "file.bin", null)
        val constrained = DownloadDestinationRulePolicy.select(input,
            listOf(rule("size", min = 1)), default)
        assertEquals(default, constrained.destination)
        val hostOnly = DownloadDestinationRulePolicy.select(input,
            listOf(rule("host", host = "example.test")), default)
        assertEquals(safeFolder, hostOnly.destination)
    }

    @Test fun authoredOrderSelectsFirstMatchingRuleAndDefaultOtherwise() {
        val first = safeFolder.copy(destinationKey = "first")
        val second = safeFolder.copy(destinationKey = "second")
        val selected = DownloadDestinationRulePolicy.select(
            DownloadDestinationRulePolicy.Input("example.test", "a.zip", 10),
            listOf(rule("first", first, extension = "zip"), rule("second", second, host = "example.test")), default,
        )
        assertEquals(first, selected.destination)
        assertEquals("first", selected.matchedRuleId)
        assertEquals(default, DownloadDestinationRulePolicy.select(
            DownloadDestinationRulePolicy.Input("other.test", "a.bin", 10), emptyList(), default,
        ).destination)
    }

    @Test fun manualChoicePrecedesRulesAndUntrustedManualDoesNotSilentlyFallback() {
        val rules = listOf(rule("rule", host = "example.test"))
        val input = DownloadDestinationRulePolicy.Input("example.test", "file", null)
        assertEquals(DownloadDestinationRulePolicy.Source.MANUAL,
            DownloadDestinationRulePolicy.select(input, rules, default, safeFolder).source)
        val rejected = DownloadDestinationRulePolicy.select(input, rules, default, revokedFolder)
        assertNull(rejected.destination)
        assertEquals(DownloadDestinationRulePolicy.Rejection.INVALID_MANUAL_DESTINATION, rejected.rejection)
    }

    @Test fun revokedRuleDestinationFallsBackToCurrentDefault() {
        val selection = DownloadDestinationRulePolicy.select(
            DownloadDestinationRulePolicy.Input("example.test", "file.bin", 4),
            listOf(rule("matched-but-revoked", revokedFolder, host = "example.test")), default,
        )
        assertEquals(default, selection.destination)
        assertEquals(DownloadDestinationRulePolicy.Source.CURRENT_DEFAULT, selection.source)
    }

    @Test fun invalidConstraintsAndUntrustedDefaultDoNotProduceDestinations() {
        val invalid = listOf(
            rule("empty", host = null, extension = null),
            rule("bounds", min = 10, max = 2),
            rule("wildcard", host = "*.example.test"),
            rule("path-extension", extension = "../zip"),
        )
        val selection = DownloadDestinationRulePolicy.select(
            DownloadDestinationRulePolicy.Input("example.test", "file.zip", 20), invalid,
            revokedFolder,
        )
        assertNull(selection.destination)
        assertEquals(DownloadDestinationRulePolicy.Rejection.NO_TRUSTED_DESTINATION, selection.rejection)
    }

    @Test fun capsRuleCountAndRejectsPathsAsDestinationKeys() {
        val excessive = List(DownloadDestinationRulePolicy.MAX_RULES + 1) { rule("r$it", host = "example.test") }
        val result = DownloadDestinationRulePolicy.select(
            DownloadDestinationRulePolicy.Input("example.test", "a.zip", 1), excessive, default,
        )
        assertEquals(default, result.destination)
        assertEquals(null, DownloadDestinationRulePolicy.select(
            DownloadDestinationRulePolicy.Input("example.test", "a.zip", 1),
            listOf(rule("bad-target", safeFolder.copy(destinationKey = "../outside"), host = "example.test")), default,
        ).matchedRuleId)
    }
}
