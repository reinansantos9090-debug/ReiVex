package com.reivex.browser.settings

import com.reivex.browser.dashboard.toolSections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCatalogTest {
    @Test fun catalogPrivacyAndToolsUseDistinctRoundedGlyphs() {
        val catalog = SettingsTarget.entries.map { it.icon().name }
        val privacy = BrowserDataControl.entries.map { it.icon().name }
        val tools = toolSections.flatMap { section -> section.tools.map { it.route.icon.name } }
        listOf(catalog, privacy, tools).forEach { icons ->
            assertTrue(icons.isNotEmpty())
            assertTrue(icons.all { it.startsWith("Rounded.") })
            assertEquals(icons.size, icons.toSet().size)
        }
    }

    @Test fun browserSearchUsesOnlyExistingBrowserRoutes() {
        assertEquals(listOf(SettingsTarget.ADS), findBrowserSettingsTargets("listas de filtros"))
        assertEquals(listOf(SettingsTarget.HTTPS_FIRST), findBrowserSettingsTargets("priorizar https"))
        assertEquals(listOf(SettingsTarget.PASSWORD_GENERATOR), findBrowserSettingsTargets("senha aleatória"))
        assertEquals(listOf(SettingsTarget.SITE_DISPLAY), findBrowserSettingsTargets("user agent personalizado"))
        assertTrue(findBrowserSettingsTargets("criptografia portas").isEmpty())
        assertTrue(findBrowserSettingsTargets("backup de favoritos").isEmpty())
    }

    @Test fun preservesTheSixSectionsInOrderAndEverySettingIsReachableOnce() {
        assertEquals(listOf("Geral", "Downloads e torrents", "Navegador", "Ferramentas e rede",
            "Armazenamento e backup", "Sobre o ReiVex"), SettingsGroup.entries.map { it.label })
        assertEquals(listOf("Fila e conexões", "Rede e limites", "Gerenciamento"),
            SettingsGroup.DOWNLOADS.sections.map { it.title })
        val entries = SettingsGroup.entries.flatMap { it.sections.flatMap(SettingsSection::targets) }
        assertEquals(SettingsTarget.entries.toSet(), entries.toSet())
        assertTrue(entries.groupingBy { it }.eachCount().values.all { it == 1 })

        val generalTargets = SettingsGroup.GENERAL.sections.flatMap(SettingsSection::targets)
        val browserTargets = SettingsGroup.BROWSER.sections.flatMap(SettingsSection::targets)
        val storageTargets = SettingsGroup.STORAGE.sections.flatMap(SettingsSection::targets)
        assertFalse(SettingsTarget.SITE_DISPLAY in generalTargets)
        assertTrue(SettingsTarget.SITE_DISPLAY in browserTargets)
        assertTrue(SettingsTarget.HTTPS_FIRST in browserTargets)
        assertTrue(SettingsTarget.PASSWORD_GENERATOR in browserTargets)
        assertFalse(SettingsTarget.FAVORITES_BACKUP in browserTargets)
        assertTrue(SettingsTarget.FAVORITES_BACKUP in storageTargets)
    }

    @Test fun findsTheExistingDownloadOutcomeNotificationControls() {
        listOf("som de download", "vibracao", "falhas de download", "não perturbe").forEach { query ->
            assertTrue("Notificações não encontradas para $query", SettingsTarget.NOTIFICATIONS in findSettingsTargets(query))
        }
        assertTrue(findBrowserSettingsTargets("som de download").isEmpty())
    }

    @Test fun searchPreservesLabelsAndTheUnambiguousFormerSectionAlias() {
        assertEquals(listOf(SettingsTarget.SITE_DISPLAY), findSettingsTargets("visualizacao de sites"))
        assertEquals(listOf(SettingsTarget.SITE_DISPLAY), findSettingsTargets("sessao e visualizacao"))
        assertEquals(listOf(SettingsTarget.FAVORITES_BACKUP), findSettingsTargets("backup de favoritos"))
        assertTrue(SettingsTarget.TORRENT in findSettingsTargets("criptografia portas"))
        assertTrue(SettingsTarget.QUEUE in findSettingsTargets("conexoes buffer"))
        assertTrue(findSettingsTargets("preto amoled").isEmpty())
        assertTrue(findSettingsTargets("amoled").isEmpty())
        assertTrue(SettingsTarget.APPEARANCE in findSettingsTargets("cores dinamicas"))
        assertTrue(SettingsTarget.BATCH in findSettingsTargets("lote txt"))
        assertTrue(SettingsTarget.VIDEO_PLAYER in findSettingsTargets("gestos pip"))
        listOf("miniaturas", "ordenação", "cache de miniaturas", "continuar assistindo", "restaurar padrões")
            .forEach { assertTrue("Player não encontrado para $it", SettingsTarget.VIDEO_PLAYER in findSettingsTargets(it)) }
        listOf("retomar", "orientação", "margem", "zoom", "picture-in-picture", "pip")
            .forEach { assertTrue("Player não encontrado para $it", SettingsTarget.VIDEO_PLAYER in findSettingsTargets(it)) }
        assertTrue(SettingsTarget.CLEANUP in findSettingsTargets("limpar itens locais"))
        assertTrue(SettingsTarget.HTTPS_FIRST in findSettingsTargets("priorizar https"))
        assertFalse(findSettingsTargets("    ").isNotEmpty())
    }
}
