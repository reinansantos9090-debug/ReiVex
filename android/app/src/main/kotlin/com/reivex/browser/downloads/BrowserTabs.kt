package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Add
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.reivex.browser.ui.components.VexScreenHeader
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only the selected tab owns a live WebView; inactive tabs retain history and a small RAM-only preview. */
internal class BrowserTab(val initialUrl:String="",val headers:Map<String,String> = emptyMap(),val id:String=java.util.UUID.randomUUID().toString(), val openerId: String? = null) {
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
    var homeRendererRevision by mutableIntStateOf(0)
    var rendererRecoveryRequired by mutableStateOf(false)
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
    onSaveOfflineBatch: (() -> Unit)? = null,
    onReorder: ((BrowserTabReorderPolicy.Overview, movingId: String, targetId: String) -> Unit)? = null,
    treeEnabled: Boolean = false,
    onToggleTree: (() -> Unit)? = null,
    overviewLayout: BrowserTabOverviewLayout = BrowserTabOverviewLayout.GRID,
    onOverviewLayoutChange: ((BrowserTabOverviewLayout) -> Unit)? = null,
    profileScope: String = "normal",
    onCloseSelected: ((BrowserTabBatchPolicy.MultiClosePlan) -> Unit)? = null,
    onReviewCollectedLinks: (() -> Unit)? = null,
) {
    val organized = !privateMode && onPlacement != null
    val compactLayout = !privateMode && overviewLayout == BrowserTabOverviewLayout.COMPACT
    var selectingTabs by remember(profileScope, privateMode) { mutableStateOf(false) }
    val selectedTabIds = remember(profileScope, privateMode) { mutableStateSetOf<String>() }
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
    val treeLayout = if (organized && treeEnabled && tabs.size <= BrowserTabTreePolicy.MAX_VISIBLE_TABS) {
        BrowserTabTreePolicy.arrange(
            tabs.map(BrowserTab::id),
            tabs.associate { it.id to it.openerId },
            filtered = query.isNotBlank() || filter != null,
            hasPinnedOrGroupedTabs = hasPins || tabs.any { it.placement.groupId != null },
        ).takeIf { it.treeApplied && it.entries.size == tabs.size }
    } else null
    val treeEntries = treeLayout?.entries?.associateBy { it.tabId }.orEmpty()
    val displayedTabs = treeLayout?.entries?.let { entries ->
        val byId = tabs.associateBy(BrowserTab::id)
        entries.map { byId.getValue(it.tabId) }
    } ?: visibleTabs
    val selectionContext = "$profileScope|$query|${filter.orEmpty()}|${if (treeLayout != null) "tree" else if (compactLayout) "compact" else "grid"}"
    val selectionSnapshot = if (selectingTabs) tabs.map { BrowserTabBatchItem(it.id, it.placement.pinned) } else emptyList()
    val allVisible = if (selectingTabs) BrowserTabBatchPolicy.selectAllVisible(
        displayedTabs.map { it.id }, selectionSnapshot,
    ) else emptySet()
    val effectiveSelection = if (selectingTabs) selectedTabIds.intersect(allVisible) else emptySet()
    LaunchedEffect(allVisible, selectingTabs) {
        if (selectingTabs) selectedTabIds.retainAll(allVisible) else selectedTabIds.clear()
    }
    val reorderOverview = if (treeLayout == null && organized && !selectingTabs && onReorder != null &&
        (filter == null || activeGroup != null)) BrowserTabReorderPolicy.capture(
        tabs.map { BrowserTabReorderItem(it.id, it.placement.pinned, it.placement.groupId) },
        profileId = profileScope,
        privateMode = privateMode,
        query = query,
        groupFilter = activeGroup?.id,
    ) else null
    val movableTabIds = reorderOverview?.movableIds?.toSet().orEmpty()
    val reorderOverviewState = rememberUpdatedState(reorderOverview)
    val reorderBounds = remember { mutableStateMapOf<String, Rect>() }
    var reorderGridBounds by remember { mutableStateOf<Rect?>(null) }
    var draggingTabId by remember { mutableStateOf<String?>(null) }
    var reorderDragDelta by remember { mutableStateOf(Offset.Zero) }
    var reorderPointerRoot by remember { mutableStateOf(Offset.Zero) }
    var reorderDropTargetId by remember { mutableStateOf<String?>(null) }
    val reorderCallbackState = rememberUpdatedState(onReorder)
    fun reorderContextMatches(expected: BrowserTabReorderPolicy.Overview): Boolean =
        !selectingTabs && query.isBlank() && filter == expected.groupId &&
            expected == reorderOverviewState.value
    var menu by remember { mutableStateOf(false) }
    var confirmCloseAll by remember { mutableStateOf(false) }
    var pendingBatch by remember { mutableStateOf<BrowserTabBatchPlan?>(null) }
    var pendingSelectedClose by remember(profileScope, privateMode) {
        mutableStateOf<BrowserTabBatchPolicy.MultiClosePlan?>(null)
    }
    fun cancelSelection() {
        pendingSelectedClose = null
        selectingTabs = false
        selectedTabIds.clear()
    }
    val flatOrder = treeLayout == null && query.isBlank() && filter == null && tabs.none { it.placement.groupId != null }
    fun requestBatch(plan: BrowserTabBatchPlan) {
        if (plan.requiresConfirmation) pendingBatch = plan else onCloseBatch?.invoke(plan)
    }
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
    if (confirmCloseAll) VexAlertDialog(
        onDismissRequest = { confirmCloseAll = false },
        title = { Text(if (hasPins) "Fechar guias não fixadas?" else "Fechar todas as guias?") },
        text = { Text(if (hasPins) "As guias fixadas continuarão abertas." else "O conteúdo e os formulários das páginas abertas serão descartados.") },
        confirmButton = { TextButton(onClick = { confirmCloseAll = false; onCloseAll() }, colors = actionColors) { Text("Fechar") } },
        dismissButton = { TextButton(onClick = { confirmCloseAll = false }, colors = actionColors) { Text("Cancelar") } },
    )
    pendingBatch?.takeUnless { privateMode }?.let { plan ->
        val count = plan.closeTabIds.size
        VexAlertDialog(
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
    pendingSelectedClose?.takeIf { selectingTabs && !privateMode }?.let { plan ->
        VexAlertDialog(
            onDismissRequest = ::cancelSelection,
            title = { Text(if (plan.selectedIds.size == 1) "Fechar a guia selecionada?" else "Fechar ${plan.selectedIds.size} guias selecionadas?") },
            text = { Text("As guias fixadas não serão fechadas. Conteúdo e formulários não salvos podem ser perdidos.") },
            confirmButton = { TextButton(onClick = {
                pendingSelectedClose = null
                val latest = BrowserTabBatchPolicy.resolveSelected(
                    plan, selectionSnapshot, effectiveSelection,
                    profileScope, selectionContext, privateMode,
                )
                if (latest != null) onCloseSelected?.invoke(plan)
                cancelSelection()
            }, colors = actionColors) { Text("Fechar") } },
            dismissButton = { TextButton(onClick = ::cancelSelection, colors = actionColors) { Text("Cancelar") } },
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
    androidx.activity.compose.BackHandler { if (selectingTabs) cancelSelection() else onBack() }
    val dismissThreshold=with(LocalDensity.current) { 52.dp.toPx() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            VexScreenHeader(title = if (privateMode) "Guias privadas" else "Guias", subtitle = "${tabs.size} em navegação", onBack = onBack) {
                Box {
                    IconButton(onClick={menu=true}) { Icon(Icons.Outlined.MoreVert, "Opções das guias") }
                    BrowserAuxiliaryMenu(expanded=menu,onDismissRequest={menu=false}) {
                        if (!privateMode && onCloseSelected != null) DropdownMenuItem(
                            text = { Text(if (selectingTabs) "Cancelar seleção" else "Selecionar guias") },
                            onClick = {
                                menu = false
                                selectingTabs = !selectingTabs
                                selectedTabIds.clear()
                            },
                        )
                        if (!privateMode && !selectingTabs) DropdownMenuItem(text={Text("Reabrir última guia")}, enabled=canReopen,
                            onClick={menu=false;onReopen()})
                        if (!privateMode && !selectingTabs && onSavedSessions != null) DropdownMenuItem(
                            text = { Text("Sessões de guias") },
                            onClick = { menu = false; onSavedSessions() },
                        )
                        if (!privateMode && !selectingTabs && onReviewCollectedLinks != null) DropdownMenuItem(
                            text = { Text("Links coletados") },
                            onClick = { menu = false; onReviewCollectedLinks() },
                        )
                        if (!privateMode && !selectingTabs && onSaveOfflineBatch != null) DropdownMenuItem(
                            text = { Text("Salvar guias offline") },
                            onClick = { menu = false; onSaveOfflineBatch() },
                        )
                        if (!privateMode && !selectingTabs && onOverviewLayoutChange != null) DropdownMenuItem(
                            text = { Text(if (compactLayout) "Visualização em grade" else "Visualização compacta") },
                            onClick = {
                                menu = false
                                onOverviewLayoutChange(
                                    if (compactLayout) BrowserTabOverviewLayout.GRID else BrowserTabOverviewLayout.COMPACT,
                                )
                            },
                        )
                        if (organized && !selectingTabs && onToggleTree != null) DropdownMenuItem(
                            text = { Text(if (treeEnabled) "Desativar árvore" else "Visualização em árvore") },
                            onClick = { menu = false; onToggleTree() },
                        )
                        if (organized && !selectingTabs && onSaveGroup != null) DropdownMenuItem(
                            text = { Text("Novo grupo") }, enabled = organizationGroups.size < MAX_BROWSER_TAB_GROUPS,
                            onClick = {
                                menu = false
                                editGroup = BrowserTabGroup(java.util.UUID.randomUUID().toString(), "", 0)
                            },
                        )
                        if (organized && !selectingTabs && onSaveGroup != null && activeGroup != null) DropdownMenuItem(
                            text = { Text("Editar grupo") }, onClick = { menu = false; editGroup = activeGroup },
                        )
                        if (!selectingTabs) DropdownMenuItem(text={Text(if (hasPins) "Fechar guias não fixadas" else "Fechar todas as guias")},
                            enabled = !hasPins || tabs.any { !it.placement.pinned },
                            onClick={menu=false;confirmCloseAll=true})
                    }
                }
                if (onNew != null && !selectingTabs) IconButton(onClick=onNew,modifier=Modifier.size(56.dp)){
                    Icon(Icons.Outlined.Add,"Nova guia",modifier=Modifier.size(28.dp))
                }
            }
            if (selectingTabs) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${effectiveSelection.size} selecionadas", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(enabled = allVisible.isNotEmpty(), onClick = {
                    if (effectiveSelection == allVisible) selectedTabIds.removeAll(allVisible)
                    else { selectedTabIds.clear(); selectedTabIds.addAll(allVisible) }
                }) { Text(if (allVisible.isNotEmpty() && effectiveSelection == allVisible) "Desmarcar todas" else "Selecionar todas") }
                TextButton(enabled = effectiveSelection.isNotEmpty(), onClick = {
                    val plan = BrowserTabBatchPolicy.planSelected(
                        selectionSnapshot, effectiveSelection,
                        profileScope, selectionContext, privateMode,
                    )
                    if (plan != null) pendingSelectedClose = plan
                }) { Text("Fechar") }
            }
            if (organized) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(120) },
                    label = { Text("Buscar guias") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = if (query.isBlank()) null else {
                        { IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Limpar busca") } }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
                if (organizationGroups.isNotEmpty()) Box(Modifier.padding(horizontal = 16.dp)) {
                    TextButton(onClick = { filterOpen = true }, colors = actionColors) {
                        activeGroup?.let { BrowserTabGroupDot(it.color); Spacer(Modifier.width(8.dp)) }
                        Text(activeGroup?.label ?: "Todos os grupos", maxLines = 1)
                        Icon(Icons.Outlined.ArrowDropDown, null)
                    }
                    BrowserAuxiliaryMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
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
            if (organized && treeEnabled && treeLayout == null && tabs.isNotEmpty()) {
                Text("A árvore fica disponível sem busca, filtro, grupos ou guias fixadas.",
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
            LazyVerticalGrid(columns=if (treeLayout != null || compactLayout) GridCells.Fixed(1) else GridCells.Adaptive(minSize=144.dp),contentPadding=PaddingValues(16.dp),
                horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp),
                modifier = Modifier.onGloballyPositioned { coordinates ->
                    reorderGridBounds = coordinates.boundsInRoot()
                }) {
                items(displayedTabs,key={it.id}) {tab ->
                    val treeEntry = treeEntries[tab.id]
                    var actions by remember(tab.id) { mutableStateOf(false) }
                    var chooseGroup by remember(tab.id) { mutableStateOf(false) }
                    val group = organizationGroups.firstOrNull { it.id == tab.placement.groupId }
                    var dragOffset by remember(tab.id) { mutableFloatStateOf(0f) }
                    var handleCoordinates by remember(tab.id) { mutableStateOf<LayoutCoordinates?>(null) }
                    val canMoveTab = tab.id in movableTabIds
                    var expectedOrderAtDragStart by remember(tab.id) { mutableStateOf<BrowserTabReorderPolicy.Overview?>(null) }
                    DisposableEffect(tab.id) {
                        onDispose {
                            reorderBounds.remove(tab.id)
                            if (draggingTabId == tab.id) {
                                draggingTabId = null
                                reorderDragDelta = Offset.Zero
                                reorderDropTargetId = null
                            }
                        }
                    }
                    val closeSwipe = Modifier.pointerInput(tab.id, tab.placement.pinned) {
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
                    }
                    Card(
                        onClick = {
                            if (selectingTabs) {
                                if (tab.id in allVisible && !selectedTabIds.add(tab.id)) selectedTabIds.remove(tab.id)
                            } else onSelect(tab)
                        },
                        modifier=Modifier.fillMaxWidth()
                            .then(if (treeLayout == null && !compactLayout) Modifier.aspectRatio(0.78f)
                                else Modifier.padding(start = (treeEntry?.depth ?: 0).times(14).dp))
                            .offset {
                                val reorderOffset = if (tab.id == draggingTabId) reorderDragDelta else Offset.Zero
                                IntOffset((dragOffset + reorderOffset.x).roundToInt(), reorderOffset.y.roundToInt())
                            }
                            .zIndex(if (tab.id == draggingTabId) 1f else 0f)
                            .onGloballyPositioned { coordinates ->
                                val bounds = coordinates.boundsInRoot()
                                if (reorderBounds[tab.id] != bounds) reorderBounds[tab.id] = bounds
                            }
                            .then(if (selectingTabs || canMoveTab) Modifier else closeSwipe),
                        shape=MaterialTheme.shapes.medium,
                        border=when {
                            draggingTabId != null && tab.id == reorderDropTargetId ->
                                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                            tab.id == selected -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                            else -> null
                        },
                        colors=CardDefaults.cardColors(
                            containerColor=MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        Column(
                            (if (treeLayout == null && !compactLayout) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                                .then(if (compactLayout && canMoveTab && !selectingTabs) closeSwipe else Modifier)
                                .padding(10.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 36.dp),
                                verticalAlignment=Alignment.CenterVertically,
                            ) {
                                if (selectingTabs) {
                                    Checkbox(checked = tab.id in effectiveSelection, enabled = tab.id in allVisible,
                                        onCheckedChange = { checked -> if (checked) selectedTabIds.add(tab.id) else selectedTabIds.remove(tab.id) },
                                        modifier = Modifier.semantics { contentDescription = if (tab.placement.pinned) "Guia fixada, não selecionável" else "Selecionar guia ${tab.title}" },
                                    )
                                }
                                if ((treeEntry?.depth ?: 0) > 0) {
                                    Icon(Icons.Filled.SubdirectoryArrowRight, "Guia derivada, nível ${treeEntry?.depth}",
                                        modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                }
                                val favicon = tab.favicon
                                if (favicon != null && !tab.home) Image(favicon.asImageBitmap(), null, Modifier.size(16.dp))
                                else Icon(
                                    if(tab.home)Icons.Outlined.Home else Icons.Outlined.Language,
                                    contentDescription=null,
                                    modifier=Modifier.size(16.dp),
                                    tint=MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    tab.title,
                                    Modifier.weight(1f),
                                    style=MaterialTheme.typography.bodyMedium,
                                    maxLines=1,
                                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                if (canMoveTab && !selectingTabs) {
                                    Box(
                                        Modifier.size(if (compactLayout) 48.dp else 36.dp)
                                            .onGloballyPositioned { handleCoordinates = it }
                                            .pointerInput(tab.id, canMoveTab) {
                                                detectDragGesturesAfterLongPress(
                                                    onDragStart = { start ->
                                                        expectedOrderAtDragStart = reorderOverviewState.value
                                                        draggingTabId = tab.id
                                                        reorderDragDelta = Offset.Zero
                                                        reorderPointerRoot = handleCoordinates?.localToRoot(start)
                                                            ?: reorderBounds[tab.id]?.center ?: Offset.Zero
                                                        reorderDropTargetId = tab.id
                                                    },
                                                    onDrag = { change, amount ->
                                                        change.consume()
                                                        reorderDragDelta += amount
                                                        reorderPointerRoot += amount
                                                        val viewport = reorderGridBounds
                                                        // The dragged card follows the pointer; its updated bounds
                                                        // must never win over the stationary card below it.
                                                        reorderDropTargetId = reorderOverviewState.value?.movableIds?.firstOrNull { id ->
                                                            id != tab.id && viewport?.contains(reorderPointerRoot) == true &&
                                                                reorderBounds[id]?.contains(reorderPointerRoot) == true
                                                        }
                                                    },
                                                    onDragEnd = {
                                                        val expected = expectedOrderAtDragStart
                                                        val source = draggingTabId
                                                        val target = reorderDropTargetId
                                                        if (expected != null && reorderContextMatches(expected) &&
                                                            source != null && target != null && source != target &&
                                                            reorderGridBounds?.contains(reorderPointerRoot) == true
                                                        ) reorderCallbackState.value?.invoke(expected, source, target)
                                                        expectedOrderAtDragStart = null
                                                        draggingTabId = null
                                                        reorderDragDelta = Offset.Zero
                                                        reorderDropTargetId = null
                                                    },
                                                    onDragCancel = {
                                                        expectedOrderAtDragStart = null
                                                        draggingTabId = null
                                                        reorderDragDelta = Offset.Zero
                                                        reorderDropTargetId = null
                                                    },
                                                )
                                            },
                                    ) {
                                        Icon(Icons.Filled.DragHandle, "Segure e arraste para reordenar", Modifier.size(22.dp).align(Alignment.Center))
                                    }
                                }
                                if (organized && !selectingTabs) {
                                    Box {
                                        IconButton(onClick = { actions = true }, modifier = Modifier.size(if (compactLayout) 48.dp else 36.dp)) {
                                            Icon(if (tab.placement.pinned) Icons.Outlined.PushPin else Icons.Outlined.MoreVert,
                                                "Opções de ${tab.title}", modifier = Modifier.size(18.dp))
                                        }
                                        BrowserAuxiliaryMenu(expanded = actions, onDismissRequest = { actions = false }) {
                                            reorderOverview?.takeIf { canMoveTab }?.let { expected ->
                                                BrowserTabReorderPolicy.adjacentTarget(expected, tab.id, -1)?.let { target ->
                                                    DropdownMenuItem(text = { Text("Mover para cima") }, onClick = {
                                                        actions = false
                                                        if (reorderContextMatches(expected))
                                                            reorderCallbackState.value?.invoke(expected, tab.id, target)
                                                    })
                                                }
                                                BrowserTabReorderPolicy.adjacentTarget(expected, tab.id, 1)?.let { target ->
                                                    DropdownMenuItem(text = { Text("Mover para baixo") }, onClick = {
                                                        actions = false
                                                        if (reorderContextMatches(expected))
                                                            reorderCallbackState.value?.invoke(expected, tab.id, target)
                                                    })
                                                }
                                            }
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
                                } else if (!selectingTabs) IconButton(onClick={onClose(tab)}, modifier=Modifier.size(if (compactLayout) 48.dp else 36.dp)) {
                                    Icon(Icons.Outlined.Close, "Fechar guia ${tab.title}", modifier=Modifier.size(18.dp))
                                }
                            }
                            if (treeLayout == null && !compactLayout) Box(
                                Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.background)
                                    .then(if (canMoveTab && !selectingTabs) closeSwipe else Modifier),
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
                    if (chooseGroup) VexAlertDialog(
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
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
    VexAlertDialog(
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
