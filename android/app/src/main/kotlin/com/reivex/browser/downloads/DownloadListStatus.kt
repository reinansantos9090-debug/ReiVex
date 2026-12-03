package com.reivex.browser.downloads

/** Filters for the unified list. Keep the first three ordinals for restored Android state. */
internal enum class DownloadListStatus(val label: String, private val bucket: TransferBucket? = null) {
    ALL("Todos"),
    UNFINISHED("Não concluídos"),
    COMPLETED("Concluídos"),
    ACTIVE("Em andamento", TransferBucket.RUNNING),
    WAITING("Na fila e em espera", TransferBucket.WAITING),
    RETRYING("Retentativa automática", TransferBucket.RETRYING),
    PAUSED("Pausados", TransferBucket.PAUSED),
    FAILED("Com falha", TransferBucket.ATTENTION);

    fun matches(state: String, nextAttempt: Long): Boolean = when (this) {
        ALL -> true
        UNFINISHED -> state != "COMPLETE" && state != "CANCELLED"
        COMPLETED -> state == "COMPLETE"
        else -> TransferBucket.from(state, nextAttempt) == bucket
    }
}
