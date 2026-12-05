package com.reivex.browser.filehub

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal data class LocalFolderFavorite(
    /** Opaque SAF tree URI. It is never rendered or logged. */
    val key: String,
    val uri: Uri?,
    val label: String,
    val availability: LocalFolderFavoritePolicy.Availability,
)

/**
 * Stores only SAF tree URIs already covered by a persisted read grant. It never requests or widens
 * a grant. Unavailable entries remain until the user explicitly removes them.
 */
internal class LocalFolderFavoritesStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun favorites(): List<LocalFolderFavorite> {
        val uris = synchronized(lock) { decodeUris(preferences.getString(KEY, null)) }
        return uris.map(::resolve)
    }

    fun openFavorite(key: String): Uri? {
        val present = synchronized(lock) { key in decodeUris(preferences.getString(KEY, null)) }
        if (!present) return null
        return resolve(key).takeIf { it.availability == LocalFolderFavoritePolicy.Availability.AVAILABLE }?.uri
    }

    fun addVisibleLocalFolder(uri: Uri): LocalFolderFavoritePolicy.AddResult {
        val serialized = uri.toString()
        if (!LocalFolderFavoritePolicy.isUriWithinLimit(serialized)) return LocalFolderFavoritePolicy.AddResult.INVALID_URI
        val validation = validate(uri)
        val existing = synchronized(lock) { decodeUris(preferences.getString(KEY, null)) }
        val result = LocalFolderFavoritePolicy.addResult(
            isTreeUri = validation.isTree,
            localProvider = validation.localProvider,
            existingReadGrant = validation.hasReadGrant,
            isDirectory = validation.isDirectory,
            canRead = validation.canRead,
            alreadySaved = serialized in existing,
            count = existing.size,
        )
        if (result != LocalFolderFavoritePolicy.AddResult.ADDED) return result
        return synchronized(lock) {
            val current = decodeUris(preferences.getString(KEY, null))
            when {
                serialized in current -> LocalFolderFavoritePolicy.AddResult.ALREADY_SAVED
                current.size >= LocalFolderFavoritePolicy.MAX_FAVORITES -> LocalFolderFavoritePolicy.AddResult.LIMIT_REACHED
                else -> {
                    write(current + serialized)
                    LocalFolderFavoritePolicy.AddResult.ADDED
                }
            }
        }
    }

    /** Removal is an explicit user action; stale or revoked entries are not pruned automatically. */
    fun remove(key: String): Boolean = synchronized(lock) {
        val current = decodeUris(preferences.getString(KEY, null))
        if (key !in current) false else {
            write(current.filterNot { it == key })
            true
        }
    }

    private fun resolve(raw: String): LocalFolderFavorite {
        val uri = runCatching { Uri.parse(raw) }.getOrNull()
        if (!LocalFolderFavoritePolicy.isUriWithinLimit(raw) || uri == null || uri.scheme != "content" ||
            !LocalFolderFavoritePolicy.isLocalProvider(uri.authority)) {
            return LocalFolderFavorite(raw, null, LocalFolderFavoritePolicy.displayLabel(
                LocalFolderFavoritePolicy.Availability.INVALID, null), LocalFolderFavoritePolicy.Availability.INVALID)
        }
        val validation = validate(uri)
        val availability = LocalFolderFavoritePolicy.availability(
            isValidTree = validation.isTree && validation.localProvider,
            hasExistingReadGrant = validation.hasReadGrant,
            isDirectory = validation.isDirectory,
            canRead = validation.canRead,
        )
        val label = if (availability == LocalFolderFavoritePolicy.Availability.AVAILABLE)
            LocalFolderFavoritePolicy.displayLabel(availability, validation.currentName)
        else LocalFolderFavoritePolicy.displayLabel(availability, null)
        return LocalFolderFavorite(raw, uri, label, availability)
    }

    private data class Validation(
        val isTree: Boolean,
        val localProvider: Boolean,
        val hasReadGrant: Boolean,
        val isDirectory: Boolean,
        val canRead: Boolean,
        val currentName: String?,
    )

    private fun validate(uri: Uri): Validation {
        val localProvider = LocalFolderFavoritePolicy.isLocalProvider(uri.authority)
        val isTree = uri.scheme == "content" && runCatching { DocumentsContract.isTreeUri(uri) }.getOrDefault(false)
        val hasReadGrant = runCatching {
            appContext.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        }.getOrDefault(false)
        if (!isTree || !localProvider || !hasReadGrant) {
            return Validation(isTree, localProvider, hasReadGrant, false, false, null)
        }
        // Provider state can change after reading the grant list (e.g. storage unmounted).
        return runCatching {
            val folder = DocumentFile.fromTreeUri(appContext, uri)
            Validation(isTree, localProvider, hasReadGrant, folder?.isDirectory == true,
                folder?.canRead() == true, folder?.name?.take(LocalFolderFavoritePolicy.MAX_LABEL_LENGTH))
        }.getOrElse { Validation(isTree, localProvider, hasReadGrant, false, false, null) }
    }

    private fun decodeUris(raw: String?): List<String> {
        if (raw.isNullOrBlank() || raw.length > MAX_STORED_LENGTH) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until minOf(array.length(), LocalFolderFavoritePolicy.MAX_FAVORITES))
                .mapNotNull { index -> array.optString(index).takeIf { it.isNotBlank() && it.length <= LocalFolderFavoritePolicy.MAX_URI_LENGTH } }
                .distinct()
        }.getOrDefault(emptyList())
    }

    private fun write(uris: List<String>) {
        val value = JSONArray().apply {
            uris.take(LocalFolderFavoritePolicy.MAX_FAVORITES).forEach { put(it.take(LocalFolderFavoritePolicy.MAX_URI_LENGTH)) }
        }.toString()
        preferences.edit().putString(KEY, value).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "filehub_local_folder_favorites"
        const val KEY = "favorite_tree_uris_v1"
        const val MAX_STORED_LENGTH = 66 * 1024
        val lock = Any()
    }
}

/**
 * Embeddable section for the existing Files route. The host supplies its current selected SAF tree
 * and internal navigation callback; this component has no picker and cannot widen access.
 */
@Composable
internal fun LocalFolderFavoritesSection(
    currentFolder: Uri?,
    onOpenFolder: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { LocalFolderFavoritesStore(context) }
    val scope = rememberCoroutineScope()
    var items by remember(store) { mutableStateOf(emptyList<LocalFolderFavorite>()) }
    var message by remember(store) { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        items = withContext(Dispatchers.IO) { store.favorites() }
    }
    LaunchedEffect(store) { refresh() }

    Column(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Salve a pasta local selecionada no Android para voltar a ela.", modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        TextButton(
            enabled = currentFolder != null,
            onClick = {
                val target = currentFolder ?: return@TextButton
                scope.launch {
                    val result = withContext(Dispatchers.IO) { store.addVisibleLocalFolder(target) }
                    message = when (result) {
                        LocalFolderFavoritePolicy.AddResult.ADDED -> "Pasta adicionada aos favoritos."
                        LocalFolderFavoritePolicy.AddResult.ALREADY_SAVED -> "Esta pasta já está nos favoritos."
                        LocalFolderFavoritePolicy.AddResult.INVALID_URI -> "O endereço da pasta não é válido."
                        LocalFolderFavoritePolicy.AddResult.NOT_LOCAL_TREE -> "Escolha uma pasta local compatível."
                        LocalFolderFavoritePolicy.AddResult.ACCESS_UNAVAILABLE -> "A permissão atual não permite salvar esta pasta."
                        LocalFolderFavoritePolicy.AddResult.NOT_DIRECTORY -> "A pasta não está disponível para leitura."
                        LocalFolderFavoritePolicy.AddResult.LIMIT_REACHED -> "O limite de pastas favoritas foi atingido."
                    }
                    refresh()
                }
            },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text("Favoritar pasta atual") }
        message?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
        items.forEach { favorite ->
            val available = favorite.availability == LocalFolderFavoritePolicy.Availability.AVAILABLE
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    enabled = available && favorite.uri != null,
                    onClick = {
                        scope.launch {
                            val checked = withContext(Dispatchers.IO) { store.openFavorite(favorite.key) }
                            if (checked != null) onOpenFolder(checked) else {
                                message = "A pasta não está mais disponível."
                                refresh()
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(favorite.label) }
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { store.remove(favorite.key) }
                        refresh()
                    }
                }) { Text("Remover") }
            }
        }
        if (items.isEmpty()) Text("As pastas salvas aparecerão aqui.", modifier = Modifier.padding(horizontal = 16.dp))
        HorizontalDivider()
    }
}
