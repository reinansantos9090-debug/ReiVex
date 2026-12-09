package com.reivex.browser.downloads

import com.reivex.browser.activity.ActivityKind
import com.reivex.browser.activity.LocalActivityLog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.security.MessageDigest
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.R
import com.reivex.browser.profiles.isProfileId
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.components.VexEmptyState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Local-only navigation list; there are no built-in/advertised shortcut sites. */
internal data class BrowserStartLink(
    val url: String, val title: String, val visitedAtMillis: Long? = null, val folderId: String? = null,
)

internal data class BrowserFavoriteFolder(val id: String, val name: String)

/** Backup-only projection for the explicitly selected profile. */
internal data class BrowserFavoritePortableLink(val url: String, val title: String, val folderName: String? = null)

internal class BrowserStartPageStore(context: Context, workspaceId: String? = null) {
    private val app = context.applicationContext
    private val workspace = workspaceId?.takeIf(::isProfileId)
    private val prefs = context.getSharedPreferences(
        if (workspace == null) "reivex.start_page" else "reivex.start_page.$workspace",
        Context.MODE_PRIVATE,
    )

    private val iconDirectory = File(context.filesDir, "browser-favicons").let { root ->
        if (workspace == null) root else File(root, MessageDigest.getInstance("SHA-256")
            .digest(workspace.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) })
    }

    private fun iconFile(url: String): File? = runCatching {
        val page = validatedBrowserPage(url) ?: return@runCatching null
        val host = Uri.parse(page).host?.lowercase()?.takeIf { it.isNotBlank() }
            ?: return@runCatching null
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(host.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
        File(iconDirectory, hash + ".png")
    }.getOrNull()

    /** WebView's own favicon, cached locally; no third-party favicon service. */
    fun saveFavicon(url: String, bitmap: Bitmap) {
        if (bitmap.width <= 0 || bitmap.height <= 0) return
        val file = iconFile(url) ?: return
        runCatching {
            iconDirectory.mkdirs()
            val small = Bitmap.createScaledBitmap(bitmap, 72, 72, true)
            file.outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (small !== bitmap) small.recycle()
        }
    }

    fun favicon(url: String): Bitmap? {
        val file = iconFile(url) ?: return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    fun recents(): List<BrowserStartLink> = read("recents")
    fun favorites(): List<BrowserStartLink> = synchronized(favoritesLock) { read("favorites") }

    // All favorites writers use the process-wide lock; this may run from Settings
    // while a Browser activity also has an instance of this store.
    fun backupFavorites(): List<BrowserStartLink> = synchronized(favoritesLock) {
        decodeFavorites(JSONArray(prefs.getString("favorites", "[]")))
    }

    fun backupFavoriteRecords(): List<BrowserFavoritePortableLink> = synchronized(favoritesLock) {
        val namesById = decodeFolders().associate { it.id to it.name }
        decodeFavorites(JSONArray(prefs.getString("favorites", "[]"))).map { link ->
            BrowserFavoritePortableLink(link.url, link.title, link.folderId?.let(namesById::get))
        }
    }

    /**
     * Adds favorite links and any new flat folders in one SharedPreferences commit.
     * Folder names are already flattened by the portable preview.
     */
    fun importFavoriteRecords(
        buildAdditions: (
            List<BrowserFavoritePortableLink>,
            List<BrowserFavoriteFolder>,
        ) -> List<BrowserFavoritePortableLink>,
    ): Int = synchronized(favoritesLock) {
        val oldFavorites = prefs.getString("favorites", null)
        val oldFolders = prefs.getString(FOLDER_KEY, null)
        val rawFavorites = JSONArray(oldFavorites ?: "[]")
        val current = decodeFavorites(rawFavorites)
        val namesById = decodeFolders().associate { it.id to it.name }
        val baseline = current.map { BrowserFavoritePortableLink(it.url, it.title, it.folderId?.let(namesById::get)) }
        val existingFolders = decodeFolders()
        val additions = buildAdditions(baseline, existingFolders)
        if (additions.isEmpty()) return@synchronized 0
        check(current.size + additions.size <= BROWSER_FAVORITE_LIMIT)

        val updatedFolders = decodeFolders().toMutableList()
        val idByName = updatedFolders.associate { it.name.lowercase(java.util.Locale.ROOT) to it.id }.toMutableMap()
        additions.forEach { item ->
            val checkedUrl = validatedBrowserPage(item.url)
            require(checkedUrl == item.url) { "Invalid imported bookmark URL" }
            val folderId = item.folderName?.let { name ->
                require(folderName(name) == name) { "Invalid imported folder name" }
                idByName[name.lowercase(java.util.Locale.ROOT)] ?: run {
                    check(updatedFolders.size < 40) { "Favorite folder limit reached" }
                    java.util.UUID.randomUUID().toString().also { id ->
                        updatedFolders += BrowserFavoriteFolder(id, name)
                        idByName[name.lowercase(java.util.Locale.ROOT)] = id
                    }
                }
            }
            val title = item.title.trim().filterNot(Char::isISOControl).take(160)
                .ifBlank { Uri.parse(item.url).host.orEmpty() }
            rawFavorites.put(linkJson(BrowserStartLink(item.url, title, folderId = folderId)))
        }

        val edit = prefs.edit().putString("favorites", rawFavorites.toString())
        if (updatedFolders != decodeFolders()) edit.putString(FOLDER_KEY, encodeFolders(updatedFolders))
        if (!edit.commit()) {
            val rollback = prefs.edit()
            if (oldFavorites == null) rollback.remove("favorites") else rollback.putString("favorites", oldFavorites)
            if (oldFolders == null) rollback.remove(FOLDER_KEY) else rollback.putString(FOLDER_KEY, oldFolders)
            rollback.commit()
            error("Could not persist imported favorites")
        }
        additions.size
    }

    fun importFavorites(buildAdditions: (List<BrowserStartLink>) -> List<BrowserStartLink>): Int = synchronized(favoritesLock) {
        val old = prefs.getString("favorites", null)
        val raw = JSONArray(old ?: "[]")
        val baseline = decodeFavorites(raw)
        val additions = buildAdditions(baseline)
        if (additions.isEmpty()) return@synchronized 0
        check(baseline.size + additions.size <= BROWSER_FAVORITE_LIMIT)
        additions.forEach { raw.put(linkJson(it)) }
        if (!prefs.edit().putString("favorites", raw.toString()).commit()) {
            // A failed commit can still have changed this process's memory copy.
            // Restore it to the prior value before releasing the writer lock.
            val rollback = prefs.edit()
            if (old == null) rollback.remove("favorites") else rollback.putString("favorites", old)
            rollback.apply()
            error("Could not persist imported favorites")
        }
        additions.size
    }

    fun favoriteFolders(): List<BrowserFavoriteFolder> = synchronized(favoritesLock) {
        runCatching { decodeFolders() }.getOrDefault(emptyList())
    }

    fun createFavoriteFolder(input: String): BrowserFavoriteFolder? = synchronized(favoritesLock) {
        val name = folderName(input) ?: return@synchronized null
        val folders = runCatching { decodeFolders() }.getOrNull() ?: return@synchronized null
        if (folders.size >= 40 || folders.any { it.name.equals(name, ignoreCase = true) }) return@synchronized null
        val folder = BrowserFavoriteFolder(java.util.UUID.randomUUID().toString(), name)
        prefs.edit().putString(FOLDER_KEY, encodeFolders(folders + folder)).apply()
        folder
    }

    fun renameFavoriteFolder(id: String, input: String): Boolean = synchronized(favoritesLock) {
        val name = folderName(input) ?: return@synchronized false
        val folders = runCatching { decodeFolders() }.getOrNull() ?: return@synchronized false
        if (folders.none { it.id == id } || folders.any { it.id != id && it.name.equals(name, ignoreCase = true) })
            return@synchronized false
        prefs.edit().putString(FOLDER_KEY, encodeFolders(folders.map { if (it.id == id) it.copy(name = name) else it })).apply()
        true
    }

    fun deleteFavoriteFolder(id: String): Boolean = synchronized(favoritesLock) {
        val folders = runCatching { decodeFolders() }.getOrNull() ?: return@synchronized false
        if (folders.none { it.id == id }) return@synchronized false
        val entries = runCatching { decodeFavorites(JSONArray(prefs.getString("favorites", "[]"))) }.getOrNull()
            ?: return@synchronized false
        prefs.edit().putString(FOLDER_KEY, encodeFolders(folders.filterNot { it.id == id }))
            .putString("favorites", encodeLinks(entries.map { if (it.folderId == id) it.copy(folderId = null) else it })).apply()
        true
    }

    fun moveFavorite(url: String, folderId: String?): Boolean = synchronized(favoritesLock) {
        if (folderId != null && !runCatching { decodeFolders().any { it.id == folderId } }.getOrDefault(false))
            return@synchronized false
        val entries = runCatching { decodeFavorites(JSONArray(prefs.getString("favorites", "[]"))) }.getOrNull()
            ?: return@synchronized false
        if (entries.none { it.url == url }) return@synchronized false
        write("favorites", entries.map { if (it.url == url) it.copy(folderId = folderId) else it })
        true
    }

    private fun folderName(input: String): String? =
        input.trim().takeIf { it.length in 1..64 && it.none(Char::isISOControl) }

    private fun decodeFolders(): List<BrowserFavoriteFolder> {
        val array = JSONArray(prefs.getString(FOLDER_KEY, "[]"))
        return (0 until array.length()).map { index ->
            val row = array.getJSONObject(index)
            BrowserFavoriteFolder(row.getString("id"), row.getString("name"))
        }
    }

    private fun encodeFolders(folders: List<BrowserFavoriteFolder>): String = JSONArray().apply {
        folders.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) }
    }.toString()

    fun recordVisit(url: String, title: String, visitedAtMillis: Long = System.currentTimeMillis()) {
        if (!isWebUrl(url)) return
        val cleanTitle = title.trim().ifEmpty { Uri.parse(url).host.orEmpty() }.take(160)
        val entries = listOf(BrowserStartLink(url, cleanTitle, visitedAtMillis)) +
            recents().filterNot { it.url == url }
        write("recents", entries.take(40))
    }

    fun toggleFavorite(link: BrowserStartLink) {
        if (!isWebUrl(link.url)) return
        val removing = synchronized(favoritesLock) {
            val current = favorites()
            val exists = current.any { it.url == link.url }
            val result = if (exists) {
                current.filterNot { it.url == link.url }
            } else {
                listOf(link.copy(title = link.title.trim().ifEmpty { Uri.parse(link.url).host.orEmpty() })) + current
            }
            write("favorites", result.take(BROWSER_FAVORITE_LIMIT))
            exists
        }
        LocalActivityLog.record(app, ActivityKind.BROWSER, if (removing) "Favorito removido" else "Favorito adicionado")
    }

    fun updateFavorite(oldUrl: String, newUrl: String, title: String): Boolean {
        val target = validatedBrowserPage(newUrl.trim()) ?: return false
        return synchronized(favoritesLock) {
            val entries = favorites()
            if (entries.none { it.url == oldUrl } || entries.any { it.url != oldUrl && it.url == target }) return@synchronized false
            val name = title.trim().ifBlank { Uri.parse(target).host.orEmpty() }.take(160)
            write("favorites", entries.map { if (it.url == oldUrl) it.copy(url = target, title = name) else it })
            true
        }
    }

    fun clearRecentsSince(earliest: Long) =
        write("recents", recents().filter { it.visitedAtMillis == null || it.visitedAtMillis < earliest })

    fun removeRecent(url: String) = write("recents", recents().filterNot { it.url == url })
    fun clearRecents() {
        prefs.edit().remove("recents").apply()
        LocalActivityLog.record(app, ActivityKind.BROWSER, "Histórico de navegação limpo")
    }

    private fun isWebUrl(url: String): Boolean = validatedBrowserPage(url) != null

    private fun read(key: String): List<BrowserStartLink> = runCatching { readLinks(key) }.getOrDefault(emptyList())

    private fun decodeFavorites(array: JSONArray): List<BrowserStartLink> = readLinks(array).also {
        // Do not silently treat malformed local rows as empty or overwrite them.
        check(it.size == array.length())
    }

    private fun readLinks(key: String) = readLinks(JSONArray(prefs.getString(key, "[]")))

    private fun readLinks(array: JSONArray): List<BrowserStartLink> =
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val url = item.optString("url")
            if (!isWebUrl(url)) null else BrowserStartLink(
                url = url,
                title = item.optString("title").ifBlank { Uri.parse(url).host.orEmpty() },
                visitedAtMillis = item.optLong("visitedAt", -1).takeIf { it >= 0 },
                folderId = item.optString("folderId", "").ifBlank { null },
            )
        }

    private fun write(key: String, entries: List<BrowserStartLink>) =
        prefs.edit().putString(key, encodeLinks(entries)).apply()

    private fun encodeLinks(entries: List<BrowserStartLink>): String = JSONArray().apply {
        entries.forEach { put(linkJson(it)) }
    }.toString()

    private fun linkJson(link: BrowserStartLink) = JSONObject().put("url", link.url).put("title", link.title).also { item ->
        link.visitedAtMillis?.let { item.put("visitedAt", it) }
        link.folderId?.let { item.put("folderId", it) }
    }

    private companion object {
        const val FOLDER_KEY = "favorite_folders"
        val favoritesLock = Any()
    }
}

/** The same launcher R is used here and beside the text "ReiVex". */
@Composable
private fun BrandMark(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.ic_reivex_launcher_foreground),
        contentDescription = "Símbolo ReiVex",
        modifier = modifier
    )
}

/** The normal home displays the actual address field and no duplicate search box. */
@Composable
internal fun BrowserCenteredHome(
    modifier: Modifier = Modifier,
    addressBar: @Composable () -> Unit,
) {
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = BiasAlignment(horizontalBias = 0f, verticalBias = -0.20f),
    ) {
        val compact = maxHeight < 320.dp
        Box(Modifier.fillMaxWidth(0.84f), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BrandMark(Modifier.size(if (compact) 52.dp else 72.dp))
                Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                Text("ReiVex", color = Color(0xFF3D7CFF), style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Text("Pesquise e acesse seus sites.", color = Color.White,
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(if (compact) 12.dp else 28.dp))
                addressBar()
            }
        }
    }
}

@Composable
internal fun BrowserStartPage(
    search: String,
    onSearchChange: (String) -> Unit,
    onSearch: () -> Unit,
    recents: List<BrowserStartLink>,
    favorites: List<BrowserStartLink>,
    onOpen: (String) -> Unit,
    onToggleFavorite: (BrowserStartLink) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecents: () -> Unit,
    modifier: Modifier = Modifier,
    privateMode: Boolean = false,
) {
    var selectedFavorites by rememberSaveable { mutableStateOf(false) }
    var chooseList by remember { mutableStateOf(false) }
    val list = if (selectedFavorites) favorites else recents
    val favoriteUrls = remember(favorites) { favorites.mapTo(HashSet()) { it.url } }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item("brand") {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BrandMark(Modifier.size(48.dp))
                Spacer(Modifier.width(12.dp))
                VexSectionLabel("Navegador", "Pesquise e acesse seus sites.")
            }
        }
        item("search") {
            OutlinedTextField(
                value = search,
                onValueChange = onSearchChange,
                label = { Text("Pesquisar na web") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    focusedLabelColor = MaterialTheme.colorScheme.primary,
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = {
                    IconButton(onClick = onSearch, enabled = search.isNotBlank()) {
                        Icon(Icons.Filled.ArrowForward, "Pesquisar")
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onSearch() }),
            )
        }
        if (!privateMode) item("browse-list") {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VexSectionLabel(if (selectedFavorites) "Favoritos" else "Recentes")
                Box {
                    TextButton(
                        onClick = { chooseList = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    ) {
                        Text("Ver ${if (selectedFavorites) "recentes" else "favoritos"}")
                        Icon(Icons.Outlined.ArrowDropDown, null)
                    }
                    BrowserAuxiliaryMenu(expanded = chooseList, onDismissRequest = { chooseList = false }) {
                        DropdownMenuItem(text = { Text("Páginas recentes") },
                            onClick = { selectedFavorites = false; chooseList = false })
                        DropdownMenuItem(text = { Text("Favoritos") },
                            onClick = { selectedFavorites = true; chooseList = false })
                    }
                }
            }
        }
        if (!privateMode && !selectedFavorites && recents.isNotEmpty()) item("clear-recents") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onClearRecents,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                ) { Text("Limpar recentes") }
            }
        }
        if (!privateMode && list.isEmpty()) item("empty") {
            VexEmptyState(
                title = if (selectedFavorites) "Sem favoritos" else "Sem páginas recentes",
                message = if (selectedFavorites) "Salve uma página para acessá-la aqui."
                    else "As páginas visitadas vão aparecer aqui.",
            )
        }
        if (!privateMode) items(list, key = { it.url }) { link ->
            BrowserStartPageRow(
                link = link,
                isFavorite = link.url in favoriteUrls,
                inFavorites = selectedFavorites,
                onOpen = { onOpen(link.url) },
                onToggleFavorite = { onToggleFavorite(link) },
                onRemoveRecent = { onRemoveRecent(link.url) },
            )
        }
    }
}

// A browser start page can show multiple rows at once. Do not contend with transfers
// or decode on the UI thread. No network lookup is done for a missing icon.
private val browserIconReads = Dispatchers.IO.limitedParallelism(2)

@Composable
internal fun rememberBrowserFavicon(url: String, store: BrowserStartPageStore): Bitmap? = key(url, store) {
    val icon by produceState<Bitmap?>(null) {
        value = withContext(browserIconReads) { store.favicon(url) }
    }
    icon
}

@Composable
private fun BrowserStartPageRow(
    link: BrowserStartLink,
    isFavorite: Boolean,
    inFavorites: Boolean,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRemoveRecent: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val store = remember(context.applicationContext) { BrowserStartPageStore(context.applicationContext) }
    val favicon = rememberBrowserFavicon(link.url, store)
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
        color = MaterialTheme.colorScheme.background,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center,
            ) {
                if (favicon != null) {
                    Image(
                        bitmap = favicon.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                } else {
                    Text(
                        link.title.firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    link.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    runCatching { Uri.parse(link.url).host.orEmpty() }.getOrDefault(link.url),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.MoreVert, "Opções da página")
                }
                BrowserAuxiliaryMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (isFavorite) "Remover dos favoritos" else "Adicionar aos favoritos") },
                        onClick = { menuOpen = false; onToggleFavorite() },
                    )
                    if (!inFavorites) {
                        DropdownMenuItem(
                            text = { Text("Remover dos recentes") },
                            onClick = { menuOpen = false; onRemoveRecent() },
                        )
                    }
                }
            }
        }
    }
}
