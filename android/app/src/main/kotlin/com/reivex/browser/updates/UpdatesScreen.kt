package com.reivex.browser.updates

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdatesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { ReleaseRepository.get(context) }
    val statuses by repository.state.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var detailSource by rememberSaveable { mutableStateOf<String?>(null) }
    var detailRelease by rememberSaveable { mutableStateOf<Long?>(null) }
    var comparing by rememberSaveable { mutableStateOf(false) }
    var alerts by remember(context) { mutableStateOf(ReleaseNotifications.isEnabled(context)) }
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) message = "Notificações bloqueadas pelo Android. A verificação continua funcionando."
    }
    fun runOperation(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try { action() } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                message = if (error is IllegalArgumentException) error.message ?: "Dados inválidos."
                else "Não foi possível concluir a operação."
            } finally { busy = false }
        }
    }
    LaunchedEffect(repository) {
        try { repository.load(); loaded = true } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
            message = "Não foi possível ler as origens salvas."
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        TextButton(onBack) { Text("Voltar") }
        Text("Atualizações", style = MaterialTheme.typography.headlineMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ editing = "" }, enabled = !busy && loaded) { Text("Adicionar origem") }
            TextButton({ runOperation { repository.syncAll() } }, enabled = !busy && statuses.isNotEmpty()) {
                Text("Verificar agora")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Switch(checked = alerts, onCheckedChange = {
                alerts = it
                ReleaseNotifications.setEnabled(context, it)
                if (Build.VERSION.SDK_INT >= 33 && it) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            })
            Text("Notificar novas versões comparáveis")
        }
        Text("Origens públicas do GitHub. A verificação em segundo plano depende da rede e da bateria.")
        if (busy || (!loaded && message == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            if (loaded && statuses.isEmpty()) item { Text("Adicione uma origem para acompanhar as releases de um projeto.") }
            items(statuses, key = { it.source.id }) { status ->
                val source = status.source
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(source.project, style = MaterialTheme.typography.titleLarge)
                        Text(source.repository)
                        Text("Versão conhecida: ${source.knownTag.ifBlank { "não informada" }}")
                        if (status.lastAttempt > 0)
                            Text("Última tentativa: ${DateFormat.getDateTimeInstance().format(Date(status.lastAttempt))}")
                        if (status.lastSuccess > 0)
                            Text("Última verificação com sucesso: ${DateFormat.getDateTimeInstance().format(Date(status.lastSuccess))}")
                        status.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (status.releases.isEmpty()) Text(when {
                            status.lastSuccess > 0 -> "Nenhuma release neste histórico com o filtro atual."
                            status.error != null -> "Histórico indisponível."
                            else -> "Ainda não verificado."
                        })
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton({ editing = source.id }, enabled = !busy) { Text("Editar") }
                            TextButton({ removing = source.id }, enabled = !busy) { Text("Remover") }
                            TextButton({ runOperation { repository.sync(source.id) } }, enabled = !busy) { Text("Verificar") }
                        }
                        status.releases.forEach { release ->
                            TextButton(onClick = { detailSource = source.id; detailRelease = release.id }) {
                                Text(buildString {
                                    append(release.tag)
                                    if (release.prerelease) append(" • Pré-release")
                                    if (compareReleaseTag(release.tag, source.knownTag) == TagRelation.NEWER) append(" • Mais recente")
                                    if (release.opened) append(" • Aberta")
                                    if (release.installationConfirmed) append(" • Instalação confirmada")
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { id ->
        val previous = statuses.firstOrNull { it.source.id == id }?.source
        key(id) {
            ReleaseSourceEditor(previous, busy, { editing = null }) { project, slug, tag, prerelease ->
                runOperation {
                    val source = repository.saveSource(project, slug, tag, prerelease, previous?.id)
                    editing = null
                    repository.sync(source.id)
                }
            }
        }
    }
    removing?.let { id ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remover essa origem?") },
            text = { Text("O histórico dessa origem será removido desta lista.") },
            confirmButton = { TextButton({ removing = null; runOperation { repository.removeSource(id) } }) { Text("Remover") } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancelar") } })
    }
    val visibleSource = statuses.firstOrNull { it.source.id == detailSource }
    val visibleRelease = visibleSource?.releases?.firstOrNull { it.id == detailRelease }
    if (visibleSource != null && visibleRelease != null && comparing) {
        ReleaseComparisonDialog(visibleSource, visibleRelease) { comparing = false }
    } else if (visibleSource != null && visibleRelease != null) {
        val source = visibleSource.source
        val release = visibleRelease
        var confirmInstallation by remember(release.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { detailRelease = null }, title = { Text(release.title) },
            text = {
                Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(release.tag)
                    if (release.publishedAt.isNotBlank()) Text("Publicação: ${release.publishedAt.take(10)}")
                    val comparison = compareReleaseTag(release.tag, source.knownTag)
                    if (comparison == TagRelation.UNCOMPARABLE) Text("Não foi possível comparar esta tag com a versão conhecida.")
                    Text(release.notes.ifBlank { "Sem notas de release." })
                    if (visibleSource.releases.any { it.tag != release.tag })
                        TextButton(onClick = { comparing = true }) { Text("Comparar com outra versão") }
                    if (release.assets.isNotEmpty()) Text("Arquivos publicados")
                    release.assets.forEach { Text("${it.name} · ${android.text.format.Formatter.formatFileSize(context, it.size)}") }
                    TextButton({ confirmInstallation = true }, enabled = !release.installationConfirmed && !busy) {
                        Text("Marcar como instalada")
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                runOperation {
                    context.startActivity(Intent(Intent.ACTION_VIEW, officialReleaseUri(source, release)))
                    repository.markOpened(source.id, release.id)
                    detailRelease = null
                }
            }, enabled = !busy) { Text("Abrir no GitHub") } },
            dismissButton = { TextButton({ detailRelease = null }) { Text("Fechar") } },
        )
        if (confirmInstallation) AlertDialog(
            onDismissRequest = { confirmInstallation = false }, title = { Text("Confirma que já instalou esta versão?") },
            text = { Text("O ReiVex não instala nem verifica o APK. Esta ação atualiza a versão conhecida para ${release.tag}.") },
            confirmButton = { TextButton({
                confirmInstallation = false
                runOperation { repository.confirmInstalled(source.id, release.id) }
            }) { Text("Confirmar instalação") } },
            dismissButton = { TextButton({ confirmInstallation = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun ReleaseSourceEditor(
    previous: ReleaseSource?, busy: Boolean, onDismiss: () -> Unit,
    onSave: (String, String, String, Boolean) -> Unit,
) {
    var project by rememberSaveable { mutableStateOf(previous?.project.orEmpty()) }
    var slug by rememberSaveable { mutableStateOf(previous?.repository.orEmpty()) }
    var tag by rememberSaveable { mutableStateOf(previous?.knownTag.orEmpty()) }
    var prerelease by rememberSaveable { mutableStateOf(previous?.includePrerelease ?: false) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(if (previous == null) "Adicionar origem" else "Editar origem") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Informe um repositório público no GitHub. Por exemplo: dono/repositório.")
                OutlinedTextField(project, { project = it }, label = { Text("Projeto") }, singleLine = true)
                OutlinedTextField(slug, { slug = it }, label = { Text("dono/repositório") }, singleLine = true)
                OutlinedTextField(tag, { tag = it }, label = { Text("Versão conhecida (opcional)") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(prerelease, { prerelease = it })
                    Text("Incluir pré-releases")
                }
                if (slug.isNotBlank() && !ReleaseSource.validRepo(slug.trim())) Text("Use somente dono/repositório.")
            }
        },
        confirmButton = {
            TextButton({ onSave(project, slug, tag, prerelease) },
                enabled = !busy && project.isNotBlank() && project.length <= 100 && ReleaseSource.validRepo(slug.trim()) && tag.length <= 200) {
                Text("Salvar")
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}
