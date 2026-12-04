package com.reivex.browser.downloads

import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
    var preview by mutableStateOf<Bitmap?>(null)
    var favicon by mutableStateOf<Bitmap?>(null)
    var permissionRevision by mutableIntStateOf(0)
    var saved=Bundle()
    var scrollX=0;var scrollY=0
}

@Composable internal fun BrowserTabOverview(tabs:List<BrowserTab>,selected:String,onSelect:(BrowserTab)->Unit,
    onClose:(BrowserTab)->Unit,onNew:(()->Unit)?,onBack:()->Unit,
    onCloseAll:()->Unit, onReopen:()->Unit, canReopen:Boolean, privateMode:Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    var confirmCloseAll by remember { mutableStateOf(false) }
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    if (confirmCloseAll) AlertDialog(
        onDismissRequest = { confirmCloseAll = false },
        title = { Text("Fechar todas as guias?") },
        text = { Text("O conteúdo e os formulários das páginas abertas serão descartados.") },
        confirmButton = { TextButton(onClick = { confirmCloseAll = false; onCloseAll() }, colors = actionColors) { Text("Fechar todas") } },
        dismissButton = { TextButton(onClick = { confirmCloseAll = false }, colors = actionColors) { Text("Cancelar") } },
    )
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
                        DropdownMenuItem(text={Text("Fechar todas as guias")},
                            onClick={menu=false;confirmCloseAll=true})
                    }
                }
                if (onNew != null) IconButton(onClick=onNew,modifier=Modifier.size(56.dp)){
                    Icon(Icons.Filled.Add,"Nova guia",modifier=Modifier.size(28.dp))
                }
            }
            LazyVerticalGrid(columns=GridCells.Adaptive(minSize=144.dp),contentPadding=PaddingValues(16.dp),
                horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                items(tabs,key={it.id}) {tab ->
                    var dragOffset by remember(tab.id) { mutableFloatStateOf(0f) }
                    Card(
                        onClick={onSelect(tab)},
                        modifier=Modifier.fillMaxWidth().aspectRatio(0.78f)
                            .offset { IntOffset(dragOffset.roundToInt(),0) }
                            .pointerInput(tab.id) {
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
                                IconButton(onClick={onClose(tab)}, modifier=Modifier.size(36.dp)) {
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
                        }
                    }
                }
            }
        }
    }
}
