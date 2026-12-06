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
}
