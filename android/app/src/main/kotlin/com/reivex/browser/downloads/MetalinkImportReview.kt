package com.reivex.browser.downloads

/** A file is selectable only when the current queue can verify its full-file digest. */
internal data class MetalinkImportRow(
    val index: Int,
    val file: MetalinkImportParser.File,
    val disabledReason: String?,
) {
    val enabled: Boolean get() = disabledReason == null
}

internal data class MetalinkQueueCandidate(
    val index: Int,
    val name: String,
    val url: String,
    val sourceUrls: List<String>,
    val declaredSize: Long,
    val expectedHash: String,
    val hashType: String,
    val pieceReference: MetalinkPieceReference? = null,
)

internal data class MetalinkImportReview(
    val rows: List<MetalinkImportRow>,
    val selectedIndexes: Set<Int>,
    val warnings: List<String>,
) {
    fun toggle(index: Int): MetalinkImportReview {
        val row = rows.firstOrNull { it.index == index } ?: return this
        if (!row.enabled) return this
        val selected = if (index in selectedIndexes) selectedIndexes - index else selectedIndexes + index
        return copy(selectedIndexes = selected)
    }

    fun selectedFiles(): List<MetalinkImportParser.File> =
        rows.filter { it.enabled && it.index in selectedIndexes }.map { it.file }

    fun selectedQueueCandidates(): List<MetalinkQueueCandidate> =
        rows.filter { it.enabled && it.index in selectedIndexes }.map { row ->
            val file = row.file
            val digest = requireNotNull(file.digest)
            val sources = file.sources.asSequence()
                .map { it.exactUrl }
                .distinct()
                .filter { runCatching { DownloadHttp.validateUrl(it) }.isSuccess }
                .take(MetalinkMirrorPolicy.MAX_SOURCES)
                .toList()
            require(sources.isNotEmpty() && sources.first() == file.sources.first().exactUrl) {
                "A origem primária não é válida."
            }
            MetalinkQueueCandidate(
                index = row.index,
                name = file.name,
                url = sources.first(),
                sourceUrls = sources,
                declaredSize = file.size,
                expectedHash = requireNotNull(normalizeExpectedDownloadDigest(digest.hex, digest.algorithm)),
                hashType = requireNotNull(canonicalDownloadHashAlgorithm(digest.algorithm)),
                pieceReference = file.pieceTable?.let { table ->
                    MetalinkPieceReference.bind(table, file.size, digest.algorithm, digest.hex)
                },
            )
        }

    companion object {
        fun create(plan: MetalinkImportParser.Plan): MetalinkImportReview {
            val rows = plan.files.mapIndexed { index, file ->
                val reason = when {
                    file.size < 0L -> "Tamanho inválido."
                    file.name.isBlank() || file.name == "." || file.name == ".." ||
                        file.name.length > 180 || file.name.any { it == '/' || it == '\\' || it.isISOControl() } ->
                        "Nome de arquivo inválido."
                    file.sources.isEmpty() -> "Não há endereço primário compatível."
                    file.sources.size > MetalinkMirrorPolicy.MAX_SOURCES ->
                        "O manifesto contém fontes demais para este arquivo."
                    runCatching { DownloadHttp.validateUrl(file.sources.first().exactUrl) }.isFailure ->
                        "O endereço primário não é um link HTTP/HTTPS válido."
                    file.digest == null -> "Sem hash completo compatível; não é possível verificar o arquivo."
                    !strongMetalinkHash(file.digest.algorithm) -> "O manifesto precisa de SHA-256 ou SHA-512."
                    normalizeExpectedDownloadDigest(file.digest.hex, file.digest.algorithm) == null ->
                        "O hash de referência é inválido."
                    else -> null
                }
                MetalinkImportRow(index, file, reason)
            }
            return MetalinkImportReview(rows, rows.filter { it.enabled }.map { it.index }.toSet(), plan.warnings)
        }
    }
}
