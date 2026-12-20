package com.reivex.browser.downloads

import java.io.File

/**
 * C-25 / P-04 — varredura de parciais privados órfãos em
 * `filesDir/native-downloads` (`<id>.part` e `.adaptive-<id>/`), que hoje só
 * são limpos por ID conhecido; linha apagada por retenção ou morte de
 * processo entre criar arquivo e gravar a linha deixa órfão permanente.
 *
 * Segurança da varredura:
 *  - Somente leitura por padrão ([dryRun] = true): relata, não apaga.
 *  - Só reconhece os dois padrões conhecidos; qualquer outro arquivo é
 *    ignorado (nunca apagado).
 *  - Só considera órfão o que não está em [knownIds] E está parado há pelo
 *    menos [minAgeMs] (protege download recém-criado cuja linha ainda não
 *    foi lida/gravada e trabalhador ativo).
 *  - Não segue symlink para fora do diretório: o caminho canônico precisa
 *    estar dentro do diretório varrido.
 *  - Não toca em arquivos públicos (MediaStore/SAF): órfão público exige
 *    reconciliação própria com URI registrada, fora deste escopo.
 */
internal object OrphanPartSweep {

    data class Orphan(
        val id: String,
        val file: File,
        val bytes: Long,
        val lastModifiedMs: Long,
    )

    data class Report(
        val orphans: List<Orphan>,
        val deleted: List<Orphan>,
        val failed: List<Orphan>,
    ) {
        val orphanBytes: Long get() = orphans.sumOf { it.bytes }
        val deletedBytes: Long get() = deleted.sumOf { it.bytes }
    }

    private const val ADAPTIVE_PREFIX = ".adaptive-"
    private const val PART_SUFFIX = ".part"

    /** Id do download dono do arquivo, ou null se não é um parcial conhecido. */
    fun ownerId(fileName: String): String? = when {
        fileName.startsWith(ADAPTIVE_PREFIX) ->
            fileName.removePrefix(ADAPTIVE_PREFIX).takeIf { it.isNotEmpty() }
        fileName.endsWith(PART_SUFFIX) ->
            fileName.removeSuffix(PART_SUFFIX).takeIf { it.isNotEmpty() }
        else -> null
    }

    fun sweep(
        nativeDownloadsDir: File,
        knownIds: Set<String>,
        minAgeMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        dryRun: Boolean = true,
    ): Report {
        if (!nativeDownloadsDir.isDirectory) {
            return Report(emptyList(), emptyList(), emptyList())
        }
        val rootCanonical = nativeDownloadsDir.canonicalPath
        val orphans = nativeDownloadsDir.listFiles().orEmpty()
            .mapNotNull { file ->
                val id = ownerId(file.name) ?: return@mapNotNull null
                if (id in knownIds) return@mapNotNull null
                // Symlink/caminho escapando do diretório: nunca tocar.
                val canonical = runCatching { file.canonicalPath }.getOrNull()
                    ?: return@mapNotNull null
                if (!canonical.startsWith(rootCanonical + File.separator)) {
                    return@mapNotNull null
                }
                val modified = newestModifiedMs(file)
                if (nowMs - modified < minAgeMs) return@mapNotNull null
                Orphan(id, file, sizeBytes(file), modified)
            }
            .sortedBy { it.file.name }

        if (dryRun) return Report(orphans, emptyList(), emptyList())

        val deleted = mutableListOf<Orphan>()
        val failed = mutableListOf<Orphan>()
        for (orphan in orphans) {
            val ok = runCatching { orphan.file.deleteRecursively() }
                .getOrDefault(false) && !orphan.file.exists()
            if (ok) deleted += orphan else failed += orphan
        }
        return Report(orphans, deleted, failed)
    }

    private fun newestModifiedMs(file: File): Long {
        var newest = file.lastModified()
        if (file.isDirectory) {
            file.walkTopDown().forEach { child ->
                if (child.lastModified() > newest) newest = child.lastModified()
            }
        }
        return newest
    }

    private fun sizeBytes(file: File): Long =
        if (file.isDirectory) {
            file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } else {
            file.length()
        }
}
