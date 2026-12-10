package com.reivex.browser.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID

internal sealed interface DownloadAlertSound {
    data object Keep : DownloadAlertSound
    data object Default : DownloadAlertSound
    data object Silent : DownloadAlertSound
    data class Picked(val uri: Uri) : DownloadAlertSound
}

internal enum class DownloadAlertVibration { KEEP, NONE, SYSTEM, CUSTOM }

internal fun downloadVibrationPattern(text: String): LongArray? {
    if (text.length > 96) return null
    val pieces = text.trim().split(Regex("[ ,;]+"))
    if (pieces.size !in 1..16) return null
    val durations = pieces.map { it.toLongOrNull()?.takeIf { ms -> ms in 0..10_000L } ?: return null }
    val waveform = if (durations.size == 1) listOf(0L, durations.first()) else durations
    if (waveform.sum() !in 1L..10_000L || waveform.withIndex().none { it.index % 2 == 1 && it.value > 0L }) return null
    return waveform.toLongArray()
}

/** Isolated authority; the enclosing FileProvider has no other path roots. */
class DownloadAlertSoundProvider : FileProvider()

internal object DownloadAlertCustomization {
    private const val PREFS = "reivex.download_alert_customization"
    private const val MAX_SOUND_BYTES = 4L * 1024 * 1024
    private const val FILE_SUFFIX = ".notification_sounds"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(event: DownloadAlertEvent, field: String) = event.name + "_" + field
    private fun channelPref(context: Context, event: DownloadAlertEvent): String? =
        prefs(context).readDownloadString(key(event, "channel"), null)?.takeIf {
            it.startsWith(event.channelId + "_personal_") && it.length <= 180
        }

    fun settingsChannelId(context: Context, event: DownloadAlertEvent): String =
        channelPref(context, event) ?: event.channelId

    fun hasProfile(context: Context, event: DownloadAlertEvent): Boolean =
        prefs(context).readDownloadBoolean(key(event, "configured"), false)

    fun popup(context: Context): Boolean = prefs(context).readDownloadBoolean(key(DownloadAlertEvent.SUCCESS, "popup"), false)

    /**
     * A channel selected (or blocked) in Android always wins; never reroute to a different
     * alert channel just to get around an app, channel, group or user priority decision.
     */
    fun resolveChannel(context: Context, event: DownloadAlertEvent): String? {
        if (Build.VERSION.SDK_INT < 26) return event.channelId
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        val base = manager.getNotificationChannel(event.channelId) ?: return null
        if (!allowed(manager, base)) return null
        val customId = channelPref(context, event) ?: return event.channelId
        val custom = manager.getNotificationChannel(customId) ?: return null
        if (!allowed(manager, custom)) return null
        val basePriorityLocked = Build.VERSION.SDK_INT >= 29 && base.hasUserSetImportance() &&
            base.importance < custom.importance
        val baseSoundMuted = Build.VERSION.SDK_INT >= 30 && base.hasUserSetSound() && base.sound == null &&
            custom.sound != null
        // Never route an alert around something explicitly reduced in Android. If the
        // source's system choice is more restrictive than the custom route, suppress
        // the optional alert rather than risk overriding either of their controls.
        return customId.takeUnless { basePriorityLocked || baseSoundMuted }
    }

    private fun allowed(manager: NotificationManager, channel: NotificationChannel): Boolean {
        if (channel.importance <= NotificationManager.IMPORTANCE_NONE) return false
        return Build.VERSION.SDK_INT < 28 || channel.group == null ||
            manager.getNotificationChannelGroup(channel.group)?.isBlocked != true
    }

    /** Called off main after an explicit save. New application-owned attributes require a new Android channel. */
    @Synchronized fun save(
        context: Context,
        event: DownloadAlertEvent,
        sound: DownloadAlertSound,
        vibration: DownloadAlertVibration,
        customPattern: LongArray?,
        requestPopup: Boolean,
    ) {
        require(!requestPopup || event == DownloadAlertEvent.SUCCESS)
        require(vibration != DownloadAlertVibration.CUSTOM || customPattern?.let {
            downloadVibrationPattern(it.joinToString(" "))?.contentEquals(it)
        } == true) { "Informe uma vibração válida." }
        val app = context.applicationContext
        val store = prefs(app)
        var imported: File? = null
        val manager = app.getSystemService(NotificationManager::class.java)
            ?: throw IOException("Notificações indisponíveis.")
        val oldId = channelPref(app, event)
        val previousFile = store.readDownloadString(key(event, "file"), null)
        var newChannel: String? = null
        try {
            val chosen = when (sound) {
                DownloadAlertSound.Keep, DownloadAlertSound.Silent -> null
                DownloadAlertSound.Default -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                is DownloadAlertSound.Picked -> {
                    val source = sound.uri
                    if (RingtoneManager.isDefault(source)) RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    else copySelectedSound(app, source).let { file ->
                        imported = file
                        FileProvider.getUriForFile(app, app.packageName + FILE_SUFFIX, file)
                    }
                }
            }
            val edit = store.edit().putBoolean(key(event, "configured"), true)
                .putBoolean(key(event, "popup"), requestPopup)
            if (sound != DownloadAlertSound.Keep) {
                edit.putString(key(event, "sound"), chosen?.toString() ?: "")
                edit.putString(key(event, "file"), imported?.name)
            }
            if (vibration != DownloadAlertVibration.KEEP) {
                edit.putString(key(event, "vibration"), vibration.name)
                edit.putString(key(event, "pattern"), customPattern?.joinToString(" "))
            }
            if (Build.VERSION.SDK_INT >= 26) {
                DownloadOutcomeChannels.ensureEvent(app, event)
                val channelId = resolveChannel(app, event) ?: throw IOException(
                    "A categoria está desativada no Android. Use as configurações do sistema.",
                )
                val current = manager.getNotificationChannel(channelId)
                    ?: throw IOException("Categoria de notificação indisponível.")
                if (Build.VERSION.SDK_INT >= 30 && current.hasUserSetSound() && sound != DownloadAlertSound.Keep)
                    throw IOException("O Android controla o som desta categoria. Use a opção Som e vibração no Android.")
                if (Build.VERSION.SDK_INT >= 29 && current.hasUserSetImportance() &&
                    requestPopup && current.importance < NotificationManager.IMPORTANCE_HIGH)
                    throw IOException("O Android limita o pop-up desta categoria. Altere a prioridade no sistema.")
                val importance = when {
                    requestPopup -> NotificationManager.IMPORTANCE_HIGH
                    event == DownloadAlertEvent.SUCCESS && popup(app) &&
                        (Build.VERSION.SDK_INT < 29 || !current.hasUserSetImportance()) ->
                        current.importance.coerceAtMost(NotificationManager.IMPORTANCE_DEFAULT)
                    else -> current.importance
                }
                val id = event.channelId + "_personal_" + UUID.randomUUID().toString()
                val channel = NotificationChannel(id, event.label + " · personalizada", importance).apply {
                    description = "Configuração escolhida no ReiVex; as opções do Android têm prioridade."
                    lockscreenVisibility = current.lockscreenVisibility
                    setShowBadge(current.canShowBadge())
                    enableLights(current.shouldShowLights())
                    lightColor = current.lightColor
                    group = current.group
                    if (sound == DownloadAlertSound.Keep) setSound(current.sound, current.audioAttributes)
                    else setSound(chosen, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
                    when (vibration) {
                        DownloadAlertVibration.KEEP -> {
                            vibrationPattern = current.vibrationPattern
                            enableVibration(current.shouldVibrate())
                        }
                        DownloadAlertVibration.NONE -> enableVibration(false)
                        DownloadAlertVibration.SYSTEM -> enableVibration(true)
                        DownloadAlertVibration.CUSTOM -> {
                            vibrationPattern = customPattern
                            enableVibration(true)
                        }
                    }
                }
                newChannel = id
                manager.createNotificationChannel(channel)
                if (manager.getNotificationChannel(id) == null) throw IOException("O Android não criou a categoria.")
                edit.putString(key(event, "channel"), id)
            }
            if (!edit.commit()) throw IOException("Não foi possível salvar a configuração.")
        } catch (e: Exception) {
            newChannel?.let { runCatching { manager.deleteNotificationChannel(it) } }
            imported?.delete()
            throw e
        }
        if (Build.VERSION.SDK_INT >= 26 && oldId != null && newChannel != oldId) {
            runCatching { manager.deleteNotificationChannel(oldId) }
        }
        if (sound != DownloadAlertSound.Keep && previousFile != imported?.name) deleteSelectedSound(app, previousFile)
    }

    fun applyLegacy(
        builder: NotificationCompat.Builder, context: Context, event: DownloadAlertEvent,
    ): NotificationCompat.Builder = builder.apply {
        val store = prefs(context)
        val sound = store.readDownloadString(key(event, "sound"), null)
        if (sound != null) setSound(sound.takeIf { it.isNotBlank() }?.let(Uri::parse))
        val vibration = store.readDownloadString(key(event, "vibration"), null)
        when (vibration) {
            "NONE" -> setVibrate(null)
            "SYSTEM" -> setDefaults(android.app.Notification.DEFAULT_VIBRATE)
            "CUSTOM" -> store.readDownloadString(key(event, "pattern"), null)
                ?.let(::downloadVibrationPattern)?.let { setVibrate(it) }
        }
        if (event == DownloadAlertEvent.SUCCESS && popup(context)) setPriority(NotificationCompat.PRIORITY_HIGH)
    }

    private fun soundDirectory(context: Context) = File(context.filesDir, "notification-sounds")
    private val fileName = Regex("[a-f0-9-]{36}\\.[A-Za-z0-9]{1,10}")
    private fun deleteSelectedSound(context: Context, name: String?) {
        if (name != null && fileName.matches(name)) File(soundDirectory(context), name).delete()
    }

    private fun copySelectedSound(context: Context, source: Uri): File {
        require(source.scheme == "content" && source.authority != context.packageName + FILE_SUFFIX) {
            "Escolha um arquivo de áudio pelo Android."
        }
        val resolver = context.contentResolver
        val mime = resolver.getType(source)?.substringBefore(';')?.lowercase()
        require(mime == null || mime.startsWith("audio/") || mime == "application/ogg" || mime == "application/octet-stream") {
            "O arquivo selecionado não é de áudio."
        }
        val suffix = mime?.let(MimeTypeMap.getSingleton()::getExtensionFromMimeType)
            ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,10}")) } ?: "audio"
        val dir = soundDirectory(context)
        check(dir.isDirectory || dir.mkdirs())
        val file = File(dir, UUID.randomUUID().toString() + "." + suffix)
        try {
            val sourceStream = resolver.openInputStream(source) ?: throw IOException("Não foi possível ler o áudio.")
            sourceStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) throw IOException("O provedor não retornou dados de áudio.")
                        total += read
                        require(total <= MAX_SOUND_BYTES) { "Escolha um áudio de até 4 MiB." }
                        output.write(buffer, 0, read)
                    }
                    require(total > 0L) { "O áudio está vazio." }
                }
            }
            val probe = android.media.MediaMetadataRetriever()
            try {
                probe.setDataSource(file.absolutePath)
                val duration = probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                require(probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes" &&
                    duration != null && duration in 1L..30_000L) { "Escolha um áudio reconhecido com até 30 segundos." }
            } finally { probe.release() }
            return file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }
}
