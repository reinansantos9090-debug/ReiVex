package com.reivex.browser.downloads

import com.reivex.browser.diagnostics.BrowserDiagnosticSelection
import com.reivex.browser.ui.components.VexAlertDialog
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect

/** A single layout keeps the primary slot mounted when the secondary appears or changes position. */
@Composable
internal fun BrowserSplitViewport(
    modifier: Modifier = Modifier,
    secondary: (@Composable () -> Unit)?,
    primary: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier.clipToBounds(),
        content = {
            Box(Modifier.clipToBounds()) { primary() }
            if (secondary != null) Box(Modifier.clipToBounds()) { secondary() }
        },
    ) { children, bounds ->
        val width = bounds.maxWidth
        val height = bounds.maxHeight
        val split = children.size > 1
        val breakpoint = BrowserSplitPolicy.SIDE_BY_SIDE_DP.dp.roundToPx()
        val sideBySide = width >= breakpoint
        val first = BrowserSplitPolicy.primarySize(width, height, breakpoint, split)
        val primaryPane = children[0].measure(Constraints.fixed(first.width, first.height))
        val secondaryPane = children.getOrNull(1)?.measure(
            Constraints.fixed(if (sideBySide) width - first.width else width,
                if (sideBySide) height else height - first.height),
        )
        layout(width, height) {
            primaryPane.placeRelative(0, 0)
            secondaryPane?.placeRelative(if (sideBySide) first.width else 0, if (sideBySide) 0 else first.height)
        }
    }
}

@Composable
internal fun BrowserSplitPanel(
    request: BrowserSplitRequest,
    preferences: BrowserSplitPreferences,
    sessionCurrent: () -> Boolean,
    bindProfile: (WebView) -> CookieManager?,
    onClose: () -> Unit,
    isolation: BrowserDiagnosticSelection = BrowserDiagnosticSelection.STANDARD,
) {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(sessionCurrent)
    val binder by rememberUpdatedState(bindProfile)
    val secondary = remember(request) {
        BrowserSplitWebView(request, scope, { current() }, { binder(it) }, preferences, isolation)
    }
    var edit by remember(request) { mutableStateOf(false) }
    SideEffect { secondary.applyPreferences(preferences) }
    LifecycleResumeEffect(secondary) {
        secondary.resume()
        onPauseOrDispose { secondary.pause() }
    }
    DisposableEffect(secondary) { onDispose { secondary.close() } }
    Column(Modifier.fillMaxSize().clipToBounds()) {
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Segundo painel", style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.semantics { heading() }.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = secondary::back, enabled = secondary.backAvailable) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar no segundo painel")
            }
            IconButton(onClick = secondary::forward, enabled = secondary.forwardAvailable) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, "Avançar no segundo painel")
            }
            IconButton(onClick = secondary::reloadOrStop, enabled = secondary.ready) {
                if (secondary.loading) Icon(Icons.Filled.Close, "Parar carregamento do segundo painel")
                else Icon(Icons.Filled.Refresh, "Atualizar segundo painel")
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar segundo painel") }
        }
        TextButton(onClick = { edit = true }, enabled = secondary.ready,
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
            Text(secondary.visibleAddress, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        secondary.notice?.let { message ->
            Text(message, Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { context -> FrameLayout(context).also(secondary::attach) },
            onRelease = { secondary.close() },
            update = {},
        )
    }
    if (edit) BrowserSplitAddressDialog(secondary.visibleAddress, onDismiss = { edit = false }) {
        edit = false
        if (sessionCurrent()) secondary.load(it)
    }
}

@Composable
internal fun BrowserSplitAddressDialog(initial: String = "", onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    var address by remember { mutableStateOf(initial) }
    var invalid by remember { mutableStateOf(false) }
    fun submit() {
        val valid = BrowserSplitPolicy.address(address)
        if (valid == null) invalid = true else onOpen(valid)
    }
    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Abrir no segundo painel") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = address,
                    onValueChange = {
                        if (it.length <= BrowserSplitPolicy.MAX_ADDRESS_LENGTH) address = it
                        invalid = false
                    },
                    label = { Text("Endereço HTTPS") },
                    placeholder = { Text("https://exemplo.com") },
                    singleLine = true,
                    isError = invalid,
                    supportingText = if (invalid) ({ Text("Informe um endereço HTTPS válido, sem credenciais no link.") }) else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                )
                Text("Downloads, permissões e tela cheia ficam na guia principal.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = address.isNotBlank()) { Text("Abrir") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
