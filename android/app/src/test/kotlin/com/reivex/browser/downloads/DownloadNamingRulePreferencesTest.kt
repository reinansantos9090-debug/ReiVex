package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadNamingRulePreferencesTest {
    @Test fun storesOrderedRulesThroughAppPreferences() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val globalPdf = requireNotNull(DownloadNamingRules.validated(null, "pdf",
            DownloadRenameRule.Operation.Prefix("Leitura - ")))
        val hostOnly = requireNotNull(DownloadNamingRules.validated("example.test", null,
            DownloadRenameRule.Operation.ReplaceLiteral("rascunho", "")))
        val rules = listOf(hostOnly, globalPdf)
        assertEquals(emptyList<DownloadNamingRules.Rule>(), DownloadNamingRulePreferences.read(context))
        DownloadNamingRulePreferences.write(context, rules)
        assertEquals(rules, DownloadNamingRulePreferences.read(context))
        assertFalse(DownloadNamingRulePreferences.encode(rules).contains("://"))
        DownloadNamingRulePreferences.write(context, emptyList())
        assertEquals(emptyList<DownloadNamingRules.Rule>(), DownloadNamingRulePreferences.read(context))
    }

    @Test fun refusesInvalidPersistedRules() {
        assertThrows(IllegalArgumentException::class.java) {
            DownloadNamingRulePreferences.decode("""[{"host":"https://example.test/path","op":"prefix","text":"A-"}]""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            DownloadNamingRulePreferences.decode(" ".repeat(16_385))
        }
    }

    @Test fun oldRulesAndWholeByteBoundsRoundTripWithoutCoercion() {
        val old = """[{"host":"example.org","op":"prefix","text":"A-"}]"""
        val rule = DownloadNamingRulePreferences.decode(old).single()
        assertEquals(null, rule.minimumBytes)
        val sized = rule.copy(minimumBytes = 10L, maximumBytes = 42_949_672_960L)
        assertEquals(listOf(sized), DownloadNamingRulePreferences.decode(DownloadNamingRulePreferences.encode(listOf(sized))))
        for (bad in listOf("\"10\"", "10.25", "null", "-1", "1e20")) {
            val modified = old.replace("op", "minimumBytes\":$bad,\"op", ignoreCase = false)
            assertThrows(IllegalArgumentException::class.java) { DownloadNamingRulePreferences.decode(modified) }
        }
    }
}
