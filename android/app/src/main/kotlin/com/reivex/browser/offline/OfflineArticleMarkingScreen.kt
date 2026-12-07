package com.reivex.browser.offline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexEmptyState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OfflineArticleMarkingScreen(page: OfflinePage, store: BrowserOfflineStore, onBack: () -> Unit) {
    var article by remember(store, page.id) { mutableStateOf<BrowserOfflineStore.ArticleMarking?>(null) }
    var selection by remember(store, page.id) { mutableStateOf(TextFieldValue()) }
    var busy by remember(store, page.id) { mutableStateOf(true) }
    var message by remember(store, page.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(store, page.id) {
        article = withContext(Dispatchers.IO) { store.articleMarking(page.id) }
        selection = TextFieldValue(article?.text.orEmpty())
        busy = false
    }
    val current = article
    val start = selection.selection.min
    val end = selection.selection.max
    val removing = current?.marks?.any { it.start == start && it.endExclusive == end } == true
    val canMark = current != null && end - start in 1..BrowserOfflineStore.ARTICLE_MARK_LENGTH_LIMIT &&
        (removing || current.marks.size < BrowserOfflineStore.ARTICLE_MARK_LIMIT &&
            current.marks.none { it.start < end && start < it.endExclusive })
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader(page.title, "Destaques da cópia local", onBack)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (current == null) {
            if (!busy) VexEmptyState(
                title = "Sem texto para destacar",
                message = "Esta cópia não tem texto compatível.",
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            return@Column
        }
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("Toque e segure para selecionar até 400 caracteres.", style = MaterialTheme.typography.bodyMedium)
                if (current.truncated) Text(
                    "Só o começo do artigo aparece aqui. A cópia completa não foi alterada.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton(
                enabled = !busy && canMark,
                onClick = {
                    busy = true
                    val captured = current
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) { store.setArticleMark(captured, start, end, remove = removing) }
                            if (saved == null) {
                                message = "Não foi possível salvar este destaque. Confira a seleção ou reabra a cópia."
                            } else {
                                article = saved
                                selection = TextFieldValue(saved.text, TextRange(start))
                                message = if (removing) "Destaque removido." else "Trecho destacado."
                            }
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(if (removing) "Remover destaque" else "Destacar seleção") }
        }
        message?.let { Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
        val markColor = MaterialTheme.colorScheme.tertiaryContainer
        val markText = MaterialTheme.colorScheme.onTertiaryContainer
        val annotated = remember(current.text, current.marks, markColor, markText) {
            buildAnnotatedString {
                append(current.text)
                current.marks.forEach { addStyle(SpanStyle(color = markText, background = markColor), it.start, it.endExclusive) }
            }
        }
        val visual = remember(annotated) { VisualTransformation { TransformedText(annotated, OffsetMapping.Identity) } }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
            BasicTextField(
                value = selection,
                onValueChange = { value -> if (!busy && value.text == current.text) selection = value },
                readOnly = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                visualTransformation = visual,
            )
        }
    }
}
