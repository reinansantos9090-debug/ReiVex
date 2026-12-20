package com.reivex.browser.persistence

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.MessageDigest

/**
 * C-24 / P-03 / P-05 — falhar fechado em downgrade, corrupção de banco e
 * leitura corrompida de preferências, sem apagar nem sobrescrever o dado
 * existente. Nenhum caminho aqui deleta o arquivo/string original.
 */

/** Downgrade de schema: o arquivo é preservado; a abertura falha fechada. */
internal class DatabaseDowngradeException(
    databaseName: String,
    oldVersion: Int,
    newVersion: Int,
) : IllegalStateException(
    "Banco \"$databaseName\" está na versão $oldVersion, mais nova que a " +
        "versão $newVersion deste aplicativo. Os dados foram preservados; " +
        "instale uma versão compatível do ReiVex para acessá-los.",
)

/** Corrupção detectada: cópia em quarentena criada, original preservado. */
internal class DatabaseCorruptionException(
    databaseName: String,
    val quarantineCopy: File?,
) : IllegalStateException(
    "Banco \"$databaseName\" corrompido. " +
        (quarantineCopy?.let { "Cópia preservada em ${it.absolutePath}. " } ?: "") +
        "O arquivo original não foi apagado.",
)

internal object DatabaseRecovery {

    /**
     * Corpo de `SQLiteOpenHelper.onDowngrade` para os três bancos
     * (downloads, projetos, atividade). O comportamento padrão da
     * plataforma lança exceção genérica; aqui a falha é explícita,
     * recuperável (reinstalar versão compatível) e nunca destrutiva.
     */
    fun failDowngrade(
        databaseName: String,
        oldVersion: Int,
        newVersion: Int,
    ): Nothing = throw DatabaseDowngradeException(
        databaseName, oldVersion, newVersion,
    )

    /**
     * Corpo de `SQLiteOpenHelper.onCorruption`. IMPORTANTE: o handler
     * padrão da plataforma APAGA o banco corrompido; sobrescrever
     * `onCorruption` chamando este método impede essa perda. Copia o
     * arquivo (e -wal/-shm, se existirem) para
     * `filesDir/db-quarantine/` e falha fechado, sem tocar no original.
     */
    fun quarantineCorruption(context: Context, db: SQLiteDatabase): Nothing {
        val source = db.path?.let(::File)
        val name = source?.name ?: "desconhecido"
        var copy: File? = null
        if (source != null && source.isFile) {
            val dir = File(context.filesDir, "db-quarantine")
            if (dir.isDirectory || dir.mkdirs()) {
                val stamp = System.currentTimeMillis()
                val target = File(dir, "$name.$stamp.corrupt")
                copy = runCatching {
                    source.copyTo(target, overwrite = false)
                    for (suffix in listOf("-wal", "-shm")) {
                        val sidecar = File(source.path + suffix)
                        if (sidecar.isFile) {
                            sidecar.copyTo(
                                File(target.path + suffix),
                                overwrite = false,
                            )
                        }
                    }
                    target
                }.getOrNull()
            }
        }
        throw DatabaseCorruptionException(name, copy)
    }

    /**
     * `PRAGMA integrity_check` somente leitura, para diagnóstico/recuperação
     * orientada. Retorna true apenas se o resultado for exatamente "ok".
     */
    fun integrityOk(db: SQLiteDatabase): Boolean = runCatching {
        db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == "ok"
        }
    }.getOrDefault(false)
}

/**
 * Leitura de JSON em SharedPreferences que nunca transforma corrupção em
 * "lista vazia" sobrescrevível (P-05: fila de torrents e perfis).
 *
 * Contrato: se a leitura/parse falhar, o conteúdo bruto é copiado para uma
 * chave de quarentena (commit síncrono, uma cópia por conteúdo distinto) e
 * o resultado é [Result.Corrupt]; quem chama NÃO deve gravar por cima da
 * chave original a partir desse estado — deve expor erro recuperável e só
 * sobrescrever após decisão explícita do usuário (ou restauração manual a
 * partir da quarentena).
 */
internal object PrefsQuarantine {

    sealed interface Result<out T> {
        class Ok<T>(val value: T) : Result<T>

        /** [raw] preservado em [quarantineKey]; original intocado. */
        class Corrupt(
            val raw: String,
            val quarantineKey: String,
            val cause: Throwable,
        ) : Result<Nothing>
    }

    fun <T> read(
        prefs: SharedPreferences,
        key: String,
        default: () -> T,
        parse: (String) -> T,
    ): Result<T> {
        val raw = try {
            prefs.getString(key, null)
        } catch (e: ClassCastException) {
            // Tipo errado gravado na chave: também é corrupção, não vazio.
            return corrupt(prefs, key, raw = "", cause = e)
        } ?: return Result.Ok(default())
        return try {
            Result.Ok(parse(raw))
        } catch (e: Exception) {
            corrupt(prefs, key, raw, e)
        }
    }

    private fun corrupt(
        prefs: SharedPreferences,
        key: String,
        raw: String,
        cause: Throwable,
    ): Result.Corrupt {
        val quarantineKey = "$key.quarantine.${fingerprint(raw)}"
        if (!prefs.contains(quarantineKey)) {
            // commit(): a cópia de quarentena precisa sobreviver à morte do
            // processo antes de qualquer outra escrita.
            prefs.edit().putString(quarantineKey, raw).commit()
        }
        return Result.Corrupt(raw, quarantineKey, cause)
    }

    private fun fingerprint(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
}
