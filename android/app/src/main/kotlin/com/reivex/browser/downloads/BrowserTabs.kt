package com.reivex.browser.downloads

import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only the selected tab owns a live WebView; inactive tabs retain history and a small RAM-only preview. */
internal class BrowserTab(val initialUrl:String="",val headers:Map<String,String> = emptyMap(),val id:String=java.util.UUID.randomUUID().toString()) {
    var title by mutableStateOf("Nova guia")
    var url by mutableStateOf(initialUrl)
    var home by mutableStateOf(initialUrl.isBlank())
    var desktopMode by mutableStateOf(false)
    /** Explicit per-tab choice wins over a site rule; null follows site/profile mode. */
    var desktopModeOverride by mutableStateOf<Boolean?>(null)
    var placement by mutableStateOf(BrowserTabPlacement())
    var preview by mutableStateOf<Bitmap?>(null)
    var favicon by mutableStateOf<Bitmap?>(null)
    var permissionRevision by mutableIntStateOf(0)
    var saved=Bundle()
    var scrollX=0;var scrollY=0
}

@Composable internal fun BrowserTabOverview(tabs:List<BrowserTab>,selected:String,onSelect:(BrowserTab)->Unit,
    onClose:(BrowserTab)->Unit,onNew:(()->Unit)?,onBack:()->Unit,
    onCloseAll:()->Unit, onReopen:()->Unit, canReopen:Boolean, privateMode:Boolean = false,
    organizationGroups: List<BrowserTabGroup> = emptyList(),
    onPlacement: ((BrowserTab, BrowserTabPlacement) -> Unit)? = null,
    onSaveGroup: ((BrowserTabGroup) -> Unit)? = null,
    onDeleteGroup: ((BrowserTabGroup) -> Unit)? = null,
    onCloseBatch: ((BrowserTabBatchPlan) -> Unit)? = null,
    onSavedSessions: (() -> Unit)? = null,
) {
    val organized = !privateMode && onPlacement != null
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<String?>(null) }
    var filterOpen by remember { mutableStateOf(false) }
    var editGroup by remember { mutableStateOf<BrowserTabGroup?>(null) }
    val activeGroup = organizationGroups.firstOrNull { it.id == filter }
    val groupOrder = organizationGroups.mapIndexed { index, group -> group.id to index }.toMap()
    val visibleTabs = if (!organized) tabs else tabs
        .filter { (activeGroup == null || it.placement.groupId == activeGroup.id) &&
            normalTabMatchesQuery(it.title, it.url, query) }
        .sortedWith(compareBy<BrowserTab>({ !it.placement.pinned }, { groupOrder[it.placement.groupId] ?: Int.MAX_VALUE }))
    val hasPins = organized && tabs.any { it.placement.pinned }
    var menu by remember { mutableStateOf(false) }
    var confirmCloseAll by remember { mutableStateOf(false) }
    var pendingBatch by remember { mutableStateOf<BrowserTabBatchPlan?>(null) }
    val flatOrder = query.isBlank() && filter == null && tabs.none { it.placement.groupId != null }
    fun requestBatch(plan: BrowserTabBatchPlan) {
        if (plan.requiresConfirmation) pendingBatch = plan else onCloseBatch?.invoke(plan)
    }
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    if (confirmCloseAll) AlertDialog(
        onDismissRequest = { confirmCloseAll = false },
        title = { Text(if (hasPins) "Fechar guias não fixadas?" else "Fechar todas as guias?") },
        text = { Text(if (hasPins) "As guias fixadas continuarão abertas." else "O conteúdo e os formulários das páginas abertas serão descartados.") },
        confirmButton = { TextButton(onClick = { confirmCloseAll = false; onCloseAll() }, colors = actionColors) { Text("Fechar") } },
        dismissButton = { TextButton(onClick = { confirmCloseAll = false }, colors = actionColors) { Text("Cancelar") } },
    )
    pendingBatch?.takeUnless { privateMode }?.let { plan ->
        val count = plan.closeTabIds.size
        AlertDialog(
            onDismissRequest = { pendingBatch = null },
            title = { Text(if (count == 1) "Fechar a guia ativa?" else "Fechar $count guias?") },
            text = { Text("Guias fixadas e a guia escolhida serão mantidas. Conteúdo não salvo pode ser perdido.") },
            confirmButton = { TextButton(onClick = {
                pendingBatch = null
                val orderStillMatches = plan.operation != BrowserTabBatchOperation.CLOSE_TO_RIGHT ||
                    flatOrder && plan.visualOrderIds == visibleTabs.map { it.id }
                if (orderStillMatches) onCloseBatch?.invoke(plan)
            }, colors = actionColors) { Text("Fechar") } },
            dismissButton = { TextButton(onClick = { pendingBatch = null }, colors = actionColors) { Text("Cancelar") } },
        )
    }
    editGroup?.let { group ->
        BrowserTabGroupDialog(group, exists = organizationGroups.any { it.id == group.id },
            onDismiss = { editGroup = null },
            onSave = { updated -> onSaveGroup?.invoke(updated); editGroup = null },
            onDelete = if (onDeleteGroup == null) null else { { selected ->
                onDeleteGroup(selected); if (filter == selected.id) filter = null; editGroup = null
            } },
        )
    }
    androidx.activity.compose.BackHandler(onBack=onBack)
    val dismissThreshold=with(LocalDensity.current) { 52.dp.toPx() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            VexScreenHeader(title = if (privateMode) "Guias privadas" else "Guias", subtitle = "${tabs.size} em navegação", onBack = onBack) {
                Box {
                    IconButton(onClick={menu=true}) { Icon(Icons.Filled.MoreVert, "Opções das guias") }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        if (!privateMode) DropdownMenuItem(text={Text("Reabrir última guia")}, enabled=canReopen,
                            onClick={menu=false;onReopen()})
                        if (!privateMode && onSavedSessions != null) DropdownMenuItem(
                            text = { Text("Sessões de guias") },
                            onClick = { menu = false; onSavedSessions() },
                        )
                        if (organized && onSaveGroup != null) DropdownMenuItem(
                            text = { Text("Novo grupo") }, enabled = organizationGroups.size < MAX_BROWSER_TAB_GROUPS,
                            onClick = {
                                menu = false
                                editGroup = BrowserTabGroup(java.util.UUID.randomUUID().toString(), "", 0)
                            },
                        )
                        if (organized && onSaveGroup != null && activeGroup != null) DropdownMenuItem(
                            text = { Text("Editar grupo") }, onClick = { menu = false; editGroup = activeGroup },
                        )
                        DropdownMenuItem(text={Text(if (hasPins) "Fechar guias não fixadas" else "Fechar todas as guias")},
                            enabled = !hasPins || tabs.any { !it.placement.pinned },
                            onClick={menu=false;confirmCloseAll=true})
                    }
                }
                if (onNew != null) IconButton(onClick=onNew,modifier=Modifier.size(56.dp)){
                    Icon(Icons.Filled.Add,"Nova guia",modifier=Modifier.size(28.dp))
                }
            }
            if (organized) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(120) },
                    label = { Text("Buscar guias") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = if (query.isBlank()) null else {
                        { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Limpar busca") } }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
                if (organizationGroups.isNotEmpty()) Box(Modifier.padding(horizontal = 16.dp)) {
                    TextButton(onClick = { filterOpen = true }, colors = actionColors) {
                        activeGroup?.let { BrowserTabGroupDot(it.color); Spacer(Modifier.width(8.dp)) }
                        Text(activeGroup?.label ?: "Todos os grupos", maxLines = 1)
                        Icon(Icons.Filled.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
                        DropdownMenuItem(text = { Text("Todos os grupos") }, onClick = { filter = null; filterOpen = false })
                        organizationGroups.forEach { group ->
                            DropdownMenuItem(
                                text = { Text("${group.label} (${tabs.count { it.placement.groupId == group.id }})") },
                                leadingIcon = { BrowserTabGroupDot(group.color) },
                                onClick = { filter = group.id; filterOpen = false },
                            )
                        }
                    }
                }
                if (visibleTabs.isEmpty()) {
                    Text(if (query.isNotBlank()) "Nenhuma guia encontrada." else "Nenhuma guia neste grupo.",
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (activeGroup != null && query.isBlank()) {
                        TextButton(onClick = { filter = null }, colors = actionColors) { Text("Ver todas as guias") }
                    }
                }
            }
            LazyVerticalGrid(columns=GridCells.Adaptive(minSize=144.dp),contentPadding=PaddingValues(16.dp),
                horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                items(visibleTabs,key={it.id}) {tab ->
                    var actions by remember(tab.id) { mutableStateOf(false) }
                    var chooseGroup by remember(tab.id) { mutableStateOf(false) }
                    val group = organizationGroups.firstOrNull { it.id == tab.placement.groupId }
                    var dragOffset by remember(tab.id) { mutableFloatStateOf(0f) }
                    Card(
                        onClick={onSelect(tab)},
                        modifier=Modifier.fillMaxWidth().aspectRatio(0.78f)
                            .offset { IntOffset(dragOffset.roundToInt(),0) }
                            .pointerInput(tab.id, tab.placement.pinned) {
                                if (tab.placement.pinned) return@pointerInput
                                var dragDistance=0f
                                detectHorizontalDragGestures(
                                    onHorizontalDrag={_,amount ->
                                        dragDistance+=amount
                                        dragOffset=dragDistance
                                    },
                                    onDragEnd={
                                        val shouldClose=abs(dragDistance)>=dismissThreshold
                                        dragOffset=0f
                                        dragDistance=0f
                                        if(shouldClose)onClose(tab)
                                    },
                                    onDragCancel={
                                        dragOffset=0f
                                        dragDistance=0f
                                    },
                                )
                            },
                        shape=RoundedCornerShape(12.dp),
                        border=if (tab.id==selected) BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface) else null,
                        colors=CardDefaults.cardColors(
                            containerColor=MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        Column(Modifier.fillMaxSize().padding(10.dp)) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 36.dp),
                                verticalAlignment=Alignment.CenterVertically,
                            ) {
                                val favicon = tab.favicon
                                if (favicon != null && !tab.home) Image(favicon.asImageBitmap(), null, Modifier.size(16.dp))
                                else Icon(
                                    if(tab.home)Icons.Outlined.Home else Icons.Outlined.Language,
                                    contentDescription=null,
                                    modifier=Modifier.size(16.dp),
                                    tint=MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    tab.title,
                                    Modifier.weight(1f),
                                    style=MaterialTheme.typography.bodyMedium,
                                    maxLines=1,
                                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                if (organized) {
                                    Box {
                                        IconButton(onClick = { actions = true }, modifier = Modifier.size(36.dp)) {
                                            Icon(if (tab.placement.pinned) Icons.Filled.PushPin else Icons.Filled.MoreVert,
                                                "Opções de ${tab.title}", modifier = Modifier.size(18.dp))
                                        }
                                        DropdownMenu(expanded = actions, onDismissRequest = { actions = false }) {
                                            DropdownMenuItem(text = { Text(if (tab.placement.pinned) "Desafixar guia" else "Fixar guia") },
                                                onClick = {
                                                    actions = false
                                                    onPlacement?.invoke(tab, tab.placement.copy(pinned = !tab.placement.pinned))
                                                })
                                            if (organizationGroups.isNotEmpty()) DropdownMenuItem(
                                                text = { Text("Mover para grupo") }, onClick = { actions = false; chooseGroup = true },
                                            )
                                            if (actions && onCloseBatch != null && !privateMode) {
                                                val items = tabs.map { BrowserTabBatchItem(it.id, it.placement.pinned) }
                                                BrowserTabBatchPolicy.closeOthers(items, tab.id, selected)?.let { plan ->
                                                    DropdownMenuItem(text = { Text("Fechar outras guias") },
                                                        onClick = { actions = false; requestBatch(plan) })
                                                }
                                                if (flatOrder) BrowserTabBatchPolicy.closeToRight(
                                                    items, visibleTabs.map { it.id }, tab.id, selected,
                                                    BrowserTabBatchDisplay.FLAT_UNFILTERED,
                                                )?.let { plan ->
                                                    DropdownMenuItem(text = { Text("Fechar guias à direita") },
                                                        onClick = { actions = false; requestBatch(plan) })
                                                }
                                            }
                                            if (!tab.placement.pinned) DropdownMenuItem(text = { Text("Fechar guia") },
                                                onClick = { actions = false; onClose(tab) })
                                        }
                                    }
                                } else IconButton(onClick={onClose(tab)}, modifier=Modifier.size(36.dp)) {
                                    Icon(Icons.Filled.Close, "Fechar guia ${tab.title}", modifier=Modifier.size(18.dp))
                                }
                            }
                            Box(
                                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.background),
                                contentAlignment=Alignment.Center,
                            ) {
                                val bitmap=tab.preview
                                if(bitmap!=null && !tab.home)Image(
                                    bitmap.asImageBitmap(),
                                    tab.title,
                                    Modifier.fillMaxSize(),
                                    contentScale=ContentScale.Crop,
                                ) else Icon(
                                    Icons.Outlined.Home,
                                    contentDescription=null,
                                    modifier=Modifier.size(32.dp),
                                    tint=MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                if(tab.home)"Início" else BrowserAdBlock.host(tab.url),
                                Modifier.fillMaxWidth().padding(top=3.dp),
                                style=MaterialTheme.typography.labelMedium,
                                maxLines=1,
                                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            if (group != null) Row(verticalAlignment = Alignment.CenterVertically) {
                                BrowserTabGroupDot(group.color)
                                Spacer(Modifier.width(5.dp))
                                Text(group.label, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (chooseGroup) AlertDialog(
                        onDismissRequest = { chooseGroup = false },
                        title = { Text("Mover guia para grupo") },
                        text = {
                            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 300.dp)) {
                                item {
                                    TextButton(onClick = {
                                        onPlacement?.invoke(tab, tab.placement.copy(groupId = null)); chooseGroup = false
                                    }, colors = actionColors) { Text("Sem grupo") }
                                }
                                organizationGroups.forEach { destination -> item(key = destination.id) {
                                    TextButton(onClick = {
                                        onPlacement?.invoke(tab, tab.placement.copy(groupId = destination.id)); chooseGroup = false
                                    }, colors = actionColors) {
                                        BrowserTabGroupDot(destination.color); Spacer(Modifier.width(8.dp)); Text(destination.label)
                                    }
                                } }
                            }
                        },
                        confirmButton = { TextButton(onClick = { chooseGroup = false }, colors = actionColors) { Text("Cancelar") } },
                    )
                }
            }
        }
    }
}

private val browserTabGroupPalette = listOf(
    Color(0xff4e99ee), Color(0xff63bc87), Color(0xffe8a654), Color(0xffcd83d5), Color(0xffeb7f7f),
)
private val browserTabGroupColorNames = listOf("Azul", "Verde", "Laranja", "Roxo", "Rosa")

@Composable private fun BrowserTabGroupDot(color: Int) {
    Box(Modifier.size(9.dp).background(browserTabGroupPalette.getOrElse(color) { browserTabGroupPalette.first() }, CircleShape))
}

@Composable private fun BrowserTabGroupDialog(
    group: BrowserTabGroup,
    exists: Boolean,
    onDismiss: () -> Unit,
    onSave: (BrowserTabGroup) -> Unit,
    onDelete: ((BrowserTabGroup) -> Unit)?,
) {
    var label by remember(group.id) { mutableStateOf(group.label) }
    var color by remember(group.id) { mutableIntStateOf(group.color) }
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (exists) "Editar grupo" else "Novo grupo") },
        text = {
            Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(label, { label = it.take(40) }, label = { Text("Nome") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Cor", Modifier.padding(top = 10.dp))
                browserTabGroupColorNames.forEachIndexed { index, name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = color == index, onClick = { color = index })
                        TextButton(onClick = { color = index }, colors = actionColors) {
                            BrowserTabGroupDot(index); Spacer(Modifier.width(8.dp)); Text(name)
                        }
                    }
                }
                if (exists && onDelete != null) TextButton(onClick = { onDelete(group) }, colors = actionColors) {
                    Text("Excluir grupo sem fechar guias")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(group.copy(label = browserTabGroupName(label), color = color)) },
                enabled = browserTabGroupName(label).isNotBlank(), colors = actionColors) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss, colors = actionColors) { Text("Cancelar") } },
    )
}
