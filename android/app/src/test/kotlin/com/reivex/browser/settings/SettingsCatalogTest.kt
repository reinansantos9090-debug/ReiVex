package com.reivex.browser.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCatalogTest {
    @Test fun preservesTheSixSectionsInOrderAndEverySettingIsReachable() {
        assertEquals(listOf("Geral e Aparência", "Downloads e Torrents", "Navegador", "Ferramentas e Rede",
            "Armazenamento e Backup", "Sobre o Aplicativo"), SettingsGroup.entries.map { it.label })
        val entries = SettingsGroup.entries.flatMap { it.sections.flatMap(SettingsSection::targets) }
        assertEquals(SettingsTarget.entries.toSet(), entries.toSet())
        assertEquals(mapOf(SettingsTarget.SITE_DISPLAY to 2, SettingsTarget.FAVORITES_BACKUP to 2),
            entries.groupingBy { it }.eachCount().filterValues { it > 1 })
    }

    @Test fun searchFindsTheRealTargetOnlyOnceEvenWhenTheMenuHasTwoEntrypoints() {
        assertEquals(listOf(SettingsTarget.SITE_DISPLAY), findSettingsTargets("visualizacao de sites"))
        assertEquals(listOf(SettingsTarget.FAVORITES_BACKUP), findSettingsTargets("backup de favoritos"))
        assertTrue(SettingsTarget.TORRENT in findSettingsTargets("criptografia portas"))
        assertTrue(SettingsTarget.QUEUE in findSettingsTargets("conexoes buffer"))
        assertTrue(SettingsTarget.APPEARANCE in findSettingsTargets("preto amoled"))
        assertTrue(SettingsTarget.BATCH in findSettingsTargets("lote txt"))
        assertTrue(SettingsTarget.VIDEO_PLAYER in findSettingsTargets("gestos pip"))
        listOf("miniaturas", "ordenação", "cache de miniaturas", "continuar assistindo", "restaurar padrões")
            .forEach { assertTrue("Player não encontrado para $it", SettingsTarget.VIDEO_PLAYER in findSettingsTargets(it)) }
        listOf("retomar", "orientação", "margem", "zoom", "picture-in-picture", "pip")
            .forEach { assertTrue("Player não encontrado para $it", SettingsTarget.VIDEO_PLAYER in findSettingsTargets(it)) }
        assertTrue(SettingsTarget.CLEANUP in findSettingsTargets("limpar itens locais"))
        assertFalse(findSettingsTargets("    ").isNotEmpty())
    }
}
