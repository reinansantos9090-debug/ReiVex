package com.reivex.browser.downloads

import android.net.Uri
import java.util.Locale

internal const val FILE_BATCH_RENAME_LIMIT = 200

internal data class FileBatchRenameItem(val source: SafFileEntry, val newName: String)

/** Only explicit files from one live directory may participate; existing names are never reused. */
internal fun planFileBatchRename(
    selected: List<SafFileEntry>,
    liveEntries: List<SafFileEntry>,
    prefix: String,
    firstNumber: Int,
): List<FileBatchRenameItem> {
    require(selected.size <= FILE_BATCH_RENAME_LIMIT) { "Selecione até $FILE_BATCH_RENAME_LIMIT arquivos por operação." }
    val stem = prefix.trim()
    require(stem.isNotEmpty()) { "Informe um prefixo para os arquivos." }
    require(firstNumber > 0 && firstNumber.toLong() + selected.size - 1 <= Int.MAX_VALUE) {
        "Informe uma numeração inicial válida."
    }
    val plan = selected.mapIndexed { index, entry ->
        val dot = entry.name.lastIndexOf('.')
        val compound = listOf(".tar.gz", ".tar.bz2", ".tar.xz")
            .firstOrNull { entry.name.endsWith(it, ignoreCase = true) && entry.name.length > it.length }
        val extension = when {
            compound != null -> entry.name.takeLast(compound.length)
            dot > 0 && dot < entry.name.lastIndex -> entry.name.substring(dot)
            else -> ""
        }
        FileBatchRenameItem(entry, "$stem${firstNumber + index}$extension")
    }
    validateFileBatchRename(plan, liveEntries)
    return plan
}

internal fun validateFileBatchRename(plan: List<FileBatchRenameItem>, liveEntries: List<SafFileEntry>) {
    require(plan.size <= FILE_BATCH_RENAME_LIMIT) { "Selecione até $FILE_BATCH_RENAME_LIMIT arquivos por operação." }
    require(plan.isNotEmpty()) { "Selecione pelo menos um arquivo." }
    require(plan.map { it.source.uri }.distinct().size == plan.size) { "Há arquivos repetidos na seleção." }
    val live = liveEntries.associateBy { it.uri }
    val occupied = liveEntries.map { it.name.lowercase(Locale.ROOT) }.toHashSet()
    val targets = HashSet<String>()
    plan.forEach { item ->
        val current = live[item.source.uri]
        require(current != null && !current.isDirectory && current.name == item.source.name) {
            "A pasta ou um arquivo mudou. Atualize a lista e faça uma nova seleção."
        }
        val name = item.newName
        require(name.isNotBlank() && name == name.trim() && name.length <= 240 && name !in setOf(".", "..") &&
            name.none { it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7f }) { "Nome de arquivo inválido." }
        require(!name.equals(current.name, ignoreCase = true)) { "O novo nome de ${current.name} não pode ser igual ao atual." }
        val folded = name.lowercase(Locale.ROOT)
        require(targets.add(folded) && folded !in occupied) { "Já existe um arquivo com um dos nomes propostos. Altere o prefixo ou a numeração." }
    }
}

internal data class FileBatchRenameResult(
    val completed: Int,
    val changedWithoutConfirmedReference: Int,
    val remaining: Int,
    val cancelled: Boolean,
    val error: String? = null,
) {
    fun message(): String = buildString {
        append("$completed arquivo(s) renomeado(s) e atualizado(s).")
        if (changedWithoutConfirmedReference > 0) append(" $changedWithoutConfirmedReference arquivo mudou de nome, mas sua referência precisa ser conferida.")
        if (remaining > 0) append(" $remaining arquivo(s) não alterado(s).")
        if (cancelled) append(" Operação interrompida; os nomes já alterados foram mantidos.")
        error?.let { append(" $it") }
    }
}

/** Run on IO. Cancellation is cooperative between provider calls, never a claimed rollback. */
internal fun executeFileBatchRename(
    repository: SafFileManagerRepository,
    parent: Uri,
    plan: List<FileBatchRenameItem>,
    cancelled: () -> Boolean,
): FileBatchRenameResult {
    var completed = 0
    var changedWithoutReference = 0
    var failure: String? = null
    try {
        if (!cancelled()) {
            validateFileBatchRename(plan, repository.list(parent))
            // Resolve every member and active/pending guard before making the first change.
            for (item in plan) {
                if (cancelled()) break
                val live = repository.resolveFileForOpen(item.source.uri, parent)
                check(live.name == item.source.name) { "Um arquivo mudou. Atualize a lista e tente novamente." }
                repository.preflightRename(item.source.uri, parent, item.newName)
            }
            for (item in plan) {
                if (cancelled()) break
                val live = repository.resolveFileForOpen(item.source.uri, parent)
                check(live.name == item.source.name) { "Um arquivo mudou. Atualize a lista e tente novamente." }
                repository.rename(item.source.uri, parent, item.newName)
                completed++
            }
        }
    } catch (problem: FileManagerCatalogUpdateException) {
        changedWithoutReference++
        failure = "Não foi possível atualizar o histórico. Confira o arquivo na pasta antes de continuar."
    } catch (problem: FileManagerProviderUriException) {
        changedWithoutReference++
        failure = "O provedor devolveu uma referência incompatível. Confira o arquivo na pasta antes de continuar."
    } catch (problem: Exception) {
        failure = if (problem is SecurityException) "A permissão da pasta não está disponível. Escolha a pasta novamente."
            else "Não foi possível continuar. Confira a permissão da pasta, os arquivos e os downloads em andamento."
    }
    return FileBatchRenameResult(completed, changedWithoutReference,
        plan.size - completed - changedWithoutReference, cancelled(), failure)
}
