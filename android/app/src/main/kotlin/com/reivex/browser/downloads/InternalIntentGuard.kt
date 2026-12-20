package com.reivex.browser.downloads

import android.content.Context
import android.content.Intent
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * DownloadsActivity must stay exported (ACTION_SEND / VIEW download links),
 * but its internal navigation extras (open queue, files-only) must not be
 * triggerable by other apps. Internal senders attach a per-install random
 * token kept in private preferences; an explicit intent from another app
 * cannot know it. The token is compared in constant time and stripped
 * before the intent is otherwise processed.
 */
internal object InternalIntentGuard {
    internal const val EXTRA_TOKEN = "com.reivex.browser.extra.INTERNAL_TOKEN"
    private const val PREFS = "internal-intent-guard"
    private const val KEY = "token"

    private fun token(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY, null)?.takeIf { it.length >= 32 }?.let { return it }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val created = bytes.joinToString("") { "%02x".format(it) }
        // commit(), not apply(): the token is embedded in PendingIntents held
        // outside the process (e.g. the home-screen widget). If the process
        // died before an async apply() reached disk, the next token would
        // differ and those intents would silently lose their internal extras
        // (widget would open Downloads without jumping to the queue).
        prefs.edit().putString(KEY, created).commit()
        return created
    }

    /** Marks [intent] as originating inside the app. Returns it for chaining. */
    fun authorize(context: Context, intent: Intent): Intent =
        intent.putExtra(EXTRA_TOKEN, token(context))

    /** True only for intents carrying this install's token. Always strips it. */
    fun consume(context: Context, intent: Intent): Boolean {
        val supplied = intent.getStringExtra(EXTRA_TOKEN)
        intent.removeExtra(EXTRA_TOKEN)
        if (supplied.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            supplied.toByteArray(Charsets.UTF_8),
            token(context).toByteArray(Charsets.UTF_8),
        )
    }
}
