package com.reivex.browser.downloads

import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** Public direct tasks only: sessions, paths, bytes and server tokens are never portable. */
internal data class PortableDownloadTask(
    val url: String, val name: String, val expectedHash: String, val hashType: String,
    val connections: Int, val rateKiB: Int, val highPriority: Boolean,
)
internal data class PortableDownloadSnapshot(
    val tasks: List<PortableDownloadTask>, val excluded: Int, val unreadable: Int = 0,
)
internal data class PortableDownloadImportResult(val added: Int, val duplicates: Int)

internal object DownloadQueuePortable {
    const val MAX_TASKS = 1000
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val FORMAT = "reivex-public-download-tasks"
    private const val ITERATIONS = 150_000
    private val magic = "ReiVexQueue1\n".toByteArray(Charsets.US_ASCII)

    fun task(item: DownloadItem, secret: JSONObject): PortableDownloadTask? = runCatching {
        val binding = downloadSessionBinding(secret)
        val url = secret.getString("url")
        if (!downloadSourceMayBeCopied(item.json, secret, binding.browserProfileBound, url)) return null
        PortableDownloadTask(url, item.name, item.json.optString("expectedHash"), item.json.optString("hashType", "SHA-256"),
            item.json.optInt(DOWNLOAD_ITEM_CONNECTIONS), item.json.optInt(DOWNLOAD_ITEM_RATE), item.json.optInt("priority") > 0)
            .also(::validate)
    }.getOrNull()

    fun validate(task: PortableDownloadTask) {
        val uri = DownloadHttp.validateUrl(task.url)
        require(task.url.length <= 16_384 && uri.rawQuery == null && uri.rawUserInfo == null && uri.rawFragment == null)
        require(task.name.isNotBlank() && task.name.length <= 200 && task.name !in setOf(".", "..") &&
            task.name.none { it == '/' || it == '\\' || it.isISOControl() })
        require(task.hashType in downloadReferenceHashChoices &&
            (task.expectedHash.isEmpty() || normalizeExpectedDownloadDigest(task.expectedHash, task.hashType) != null))
        require(task.connections == 0 || task.connections in downloadConnectionChoices)
        require(task.rateKiB in downloadableItemRates)
    }

    /** Encrypt even public links and filenames: URL paths themselves can disclose private information. */
    fun encode(snapshot: PortableDownloadSnapshot, passphrase: CharArray): ByteArray {
        require(snapshot.tasks.size <= MAX_TASKS)
        val tasks = JSONArray()
        snapshot.tasks.forEach { task ->
            validate(task)
            tasks.put(JSONObject().put("url", task.url).put("name", task.name).put("hash", task.expectedHash)
                .put("hashType", task.hashType).put("connections", task.connections).put("rateKiB", task.rateKiB)
                .put("highPriority", task.highPriority))
        }
        val bytes = JSONObject().put("format", FORMAT).put("version", 1).put("tasks", tasks)
            .toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(passphrase, salt), GCMParameterSpec(128, nonce))
        cipher.updateAAD(magic + salt)
        return try { magic + salt + nonce + cipher.doFinal(bytes) } finally { bytes.fill(0) }
    }

    fun decode(input: InputStream, passphrase: CharArray): List<PortableDownloadTask> {
        val bytes = input.readBytesBounded(MAX_BYTES + magic.size + 16 + 12 + 16)
        require(bytes.size >= magic.size + 16 + 12 + 16 && bytes.copyOfRange(0, magic.size).contentEquals(magic)) {
            "O arquivo não é um backup de tarefas compatível."
        }
        val salt = bytes.copyOfRange(magic.size, magic.size + 16)
        val nonce = bytes.copyOfRange(magic.size + 16, magic.size + 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(passphrase, salt), GCMParameterSpec(128, nonce))
        cipher.updateAAD(magic + salt)
        val plaintext = try { cipher.doFinal(bytes.copyOfRange(magic.size + 28, bytes.size)) }
        catch (_: javax.crypto.AEADBadTagException) { throw IllegalArgumentException("Senha incorreta ou backup alterado.") }
        return try {
            val root = JSONObject(plaintext.toString(Charsets.UTF_8))
            require(root.keys().asSequence().toSet() == setOf("format", "version", "tasks"))
            require(root.getString("format") == FORMAT && root.get("version") == 1)
            val records = root.getJSONArray("tasks")
            require(records.length() <= MAX_TASKS)
            (0 until records.length()).map { index ->
                val row = records.getJSONObject(index)
                require(row.keys().asSequence().toSet() == setOf("url", "name", "hash", "hashType", "connections", "rateKiB", "highPriority"))
                PortableDownloadTask(row.getString("url"), row.getString("name"), row.getString("hash"), row.getString("hashType"),
                    strictInt(row, "connections"), strictInt(row, "rateKiB"), row.get("highPriority") as? Boolean ?: error("Invalid priority"))
                    .also(::validate)
            }
        } finally { plaintext.fill(0) }
    }

    private fun strictInt(row: JSONObject, key: String): Int {
        val value = row.get(key)
        require(value is Int)
        return value
    }

    private fun key(passphrase: CharArray, salt: ByteArray): SecretKeySpec {
        require(passphrase.size in 12..256) { "Use uma senha de 12 a 256 caracteres." }
        // PBKDF2 SHA-1 is available on Android 7; AES-GCM authenticates the entire payload.
        val spec = PBEKeySpec(passphrase, salt, ITERATIONS, 256)
        val derived = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
        return try { SecretKeySpec(derived, "AES") } finally { derived.fill(0) }
    }

    private fun InputStream.readBytesBounded(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            if (count == 0) continue
            require(out.size() + count <= max) { "O backup excede o limite de leitura de 4 MiB." }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}
