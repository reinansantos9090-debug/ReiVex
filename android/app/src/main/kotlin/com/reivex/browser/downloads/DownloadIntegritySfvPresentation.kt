package com.reivex.browser.downloads

/** Portuguese labels shown by the Integridade screen when it renders SFV results. */
internal object DownloadIntegritySfvPresentation {
    const val NOTICE =
        "CRC32 ajuda a detectar alterações acidentais, mas não autentica o arquivo nem confirma sua origem."

    fun status(status: DownloadIntegritySfv.Status): String = when (status) {
        DownloadIntegritySfv.Status.MATCH -> "CRC32 corresponde"
        DownloadIntegritySfv.Status.MISMATCH -> "CRC32 diferente"
        DownloadIntegritySfv.Status.MISSING -> "Arquivo ausente nesta pasta"
        DownloadIntegritySfv.Status.NOT_FILE -> "O caminho não aponta para um arquivo"
        DownloadIntegritySfv.Status.FILE_TOO_LARGE -> "Arquivo excede o limite de leitura (8 GiB)"
        DownloadIntegritySfv.Status.READ_FAILED -> "Não foi possível ler o arquivo"
    }

    fun error(error: DownloadIntegritySfv.Error): String = when (error) {
        DownloadIntegritySfv.Error.EMPTY -> "O SFV não contém entradas válidas."
        DownloadIntegritySfv.Error.MANIFEST_TOO_LARGE -> "O SFV excede o limite de 256 KiB."
        DownloadIntegritySfv.Error.INVALID_UTF8 -> "O SFV não está codificado em UTF-8 válido."
        DownloadIntegritySfv.Error.TOO_MANY_ENTRIES -> "O SFV excede o limite de 2.000 entradas."
        DownloadIntegritySfv.Error.INVALID_LINE -> "Há uma linha inválida. Esperado: nome do arquivo e CRC32 com 8 dígitos hexadecimais."
        DownloadIntegritySfv.Error.UNSAFE_PATH -> "O SFV contém um caminho absoluto ou que sai da pasta selecionada."
        DownloadIntegritySfv.Error.DUPLICATE_PATH -> "O SFV contém nomes de arquivo duplicados."
        DownloadIntegritySfv.Error.MISSING -> "A pasta selecionada não está disponível."
        DownloadIntegritySfv.Error.NOT_FILE -> "O item selecionado não é uma pasta."
        DownloadIntegritySfv.Error.FILE_TOO_LARGE -> "O arquivo excede o limite de leitura (8 GiB)."
        DownloadIntegritySfv.Error.READ_FAILED -> "Não foi possível ler o SFV ou um arquivo local."
    }

    const val PICK_SFV_MIME = "application/octet-stream"
}