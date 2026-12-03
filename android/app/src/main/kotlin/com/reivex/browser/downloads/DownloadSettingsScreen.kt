package com.reivex.browser.downloads

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.*
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadSettingsScreen(onBack: ()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val store=remember { DownloadStore(context) }
    val prefs=remember { ReiVexPreferences(context) }
    var adMode by remember {mutableStateOf("balanced")}
    var filterStatus by remember {mutableStateOf(BrowserAdBlock.status)}
    var filterBusy by remember {mutableStateOf(false)}
    var adPicker by remember {mutableStateOf(false)}
    var parallel by remember { mutableIntStateOf(2) }
    var buffer by remember { mutableIntStateOf(256) }
    var connections by remember { mutableIntStateOf(4) }
    var rate by remember { mutableStateOf("0") }
    var retryLimit by remember { mutableStateOf("0") }
    var wifi by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var cookie by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var defaultFolder by remember { mutableStateOf("") }
    var defaultFolderName by remember { mutableStateOf("") }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { persistDownloadTree(context, uri) }
                prefs.setPreference(DOWNLOAD_DEFAULT_DESTINATION, uri.toString())
                defaultFolder = uri.toString()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Não foi possível salvar esta pasta. Escolha uma pasta gravável."
            } finally { busy = false }
        }
    }
    LaunchedEffect(defaultFolder) {
        defaultFolderName = withContext(Dispatchers.IO) { downloadTreeName(context, defaultFolder) }.orEmpty()
    }
    LaunchedEffect(Unit) {
        try { withContext(Dispatchers.IO) {
            store.ready(); adMode=prefs.getPreference("browser.ad_mode","balanced") ?: "balanced"; parallel=prefs.getPreference("downloads.parallel","2")?.toIntOrNull() ?: 2
            buffer=prefs.getPreference("downloads.buffer_kb","256")?.toIntOrNull() ?: 256
            connections=prefs.getPreference("downloads.connections","4")?.toIntOrNull() ?: 4
            rate=prefs.getPreference(DOWNLOAD_GLOBAL_RATE,"0").orEmpty()
            retryLimit=prefs.getPreference(DOWNLOAD_RETRY_LIMIT,"0").orEmpty()
            wifi=prefs.getPreference("downloads.wifi_only","false")=="true"
            defaultFolder=prefs.getPreference(DOWNLOAD_DEFAULT_DESTINATION,"").orEmpty()
        } } catch(_: Exception) { message="Não foi possível carregar as configurações" } finally { busy=false }
    }
    fun save(key: String,value: String) { scope.launch { try { withContext(Dispatchers.IO) { prefs.setPreference(key,value); if(key=="downloads.wifi_only")DownloadScheduling.reconfigure(context) } } catch(_: Exception) { message="Não foi possível salvar" } } }
    if(adPicker) {
        Column(Modifier.fillMaxSize()) {
            VexScreenHeader("Bloquear anúncios", "Escolha um nível de proteção.", onBack = { adPicker = false })
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
            listOf(
                Triple("off","Desativado","Permite anúncios e links externos."),
                Triple("balanced","Equilibrado (recomendado)","Bloqueia anúncios e banners com listas amplas e atualizadas, priorizando a compatibilidade."),
                Triple("advanced","Avançado","Acrescenta filtros de rastreamento, incômodos e regras avançadas. Alguns sites podem ser afetados.")
            ).forEach { (value,label,description) ->
                TextButton(enabled=!busy,onClick={adMode=value;BrowserAdBlock.mode=value;save("browser.ad_mode",value)}) {
                    RadioButton(selected=adMode==value,onClick=null)
                    Column(Modifier.weight(1f).padding(12.dp)) {
                        Text(label,color=MaterialTheme.colorScheme.onSurface)
                        Text(description,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text(filterStatus,Modifier.padding(20.dp),style=MaterialTheme.typography.bodyMedium)
            if(BrowserAdBlock.diagnostic.isNotBlank())
                Text("Diagnóstico do motor nativo: "+BrowserAdBlock.diagnostic,
                    Modifier.padding(horizontal=20.dp),style=MaterialTheme.typography.bodyMedium)
            TextButton(enabled=!filterBusy,onClick={scope.launch {
                filterBusy=true
                try {filterStatus=BrowserAdBlock.refresh(context)}
                catch(c:CancellationException){throw c}
                catch(_:Exception){filterStatus="Não foi possível atualizar. As listas salvas continuam ativas."}
                finally {filterBusy=false}
            }}) {Icon(Icons.Filled.Refresh,null);Text(if(filterBusy)"Atualizando…" else "Atualizar filtros")}
            Text("Os anúncios são bloqueados silenciosamente. Ao mudar o modo, recarregue a página.",
                Modifier.padding(bottom = 24.dp),style=MaterialTheme.typography.bodyMedium)
            }
        }
        LaunchedEffect(Unit) {
            try {filterStatus=BrowserAdBlock.prepare(context)}
            catch(c:CancellationException){throw c}
            catch(_:Exception){filterStatus="Não foi possível carregar os filtros"}
        }
        androidx.activity.compose.BackHandler {adPicker=false}
        return
    }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Gerenciador de downloads", "Armazenamento, rede e opções de transferência.", onBack = onBack)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DownloadSection("Navegador")
            TextButton(enabled=!busy,onClick={adPicker=true}) {
                Icon(Icons.Filled.Shield,null,Modifier.padding(end=16.dp).size(22.dp))
                Text("Bloquear anúncios",Modifier.weight(1f))
                Text(when(adMode) {"off"->"Desativado";"advanced"->"Avançado";else->"Equilibrado"})
            }
            DownloadSection("Armazenamento")
            Text("Pasta padrão: " + if (defaultFolder.isBlank()) "Downloads/ReiVex"
                else defaultFolderName.ifBlank { "Pasta selecionada" })
            Text("A pasta vale para novos downloads. Você pode escolher outra antes de iniciar.",
                style=MaterialTheme.typography.bodyMedium)
            TextButton(enabled = !busy, onClick = {
                try { folderPicker.launch(selectedDownloadTree(context, defaultFolder)) }
                catch (_: ActivityNotFoundException) { message = "O seletor de pastas do Android não está disponível." }
            }) { Text("Escolher pasta padrão") }
            if (defaultFolder.isNotBlank()) TextButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try {
                        prefs.setPreference(DOWNLOAD_DEFAULT_DESTINATION, "")
                        defaultFolder = ""
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        message = "Não foi possível restaurar a pasta padrão."
                    } finally { busy = false }
                }
            }) { Text("Usar Downloads/ReiVex") }
            DownloadSection("Fila e rede")
            DownloadOption("Downloads simultâneos",Icons.Filled.Queue)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { (1..4).forEach { n -> FilterChip(selected=parallel==n,onClick={ parallel=n; save("downloads.parallel",n.toString()) },label={ Text("$n") },enabled=!busy) } }
            Row(verticalAlignment=Alignment.CenterVertically) { Icon(Icons.Filled.Wifi,null,Modifier.padding(end=16.dp).size(22.dp)); Text("Somente Wi-Fi",Modifier.weight(1f)); Switch(wifi,{ wifi=it; save("downloads.wifi_only",it.toString()) },enabled=!busy) }
            DownloadOption("Limite global (KiB/s)", Icons.Filled.Speed)
            listOf("0" to "Sem limite", "256" to "256", "1024" to "1024", "4096" to "4096").chunked(2).forEach { options ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { (value, label) ->
                        FilterChip(selected=rate==value, onClick={ rate=value; save(DOWNLOAD_GLOBAL_RATE,value) },
                            label={ Text(label) }, enabled=!busy)
                    }
                }
            }
            Text("Compartilhado entre downloads diretos, segmentados e HLS baixado pelo ReiVex. Não se aplica à conversão adaptativa do Android.",
                style=MaterialTheme.typography.bodyMedium)
            DownloadOption("Novas tentativas automáticas", Icons.Filled.Refresh)
            listOf("0" to "Sem limite", "3" to "3", "5" to "5", "10" to "10").chunked(2).forEach { options ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { (value, label) ->
                        FilterChip(selected=retryLimit==value, onClick={ retryLimit=value; save(DOWNLOAD_RETRY_LIMIT,value) },
                            label={ Text(label) }, enabled=!busy)
                    }
                }
            }
            Text("Só para falhas temporárias. Retomar reinicia a contagem.", style=MaterialTheme.typography.bodyMedium)
            DownloadSection("Desempenho avançado")
            DownloadOption("Número de partes",Icons.Filled.CallSplit)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(1,2,4,8,16).forEach { n -> FilterChip(selected=connections==n,onClick={ connections=n; save("downloads.connections",n.toString()) },label={ Text("$n") },enabled=!busy) } }
            Text("Mais conexões podem ajudar em servidores que aceitam faixas de bytes. O ReiVex usa uma conexão quando isso não é seguro. Alterações valem na próxima transferência ou retomada.",style=MaterialTheme.typography.bodyMedium)
            DownloadOption("Buffer de transferência",Icons.Filled.Memory)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(64,128,256,512).forEach { n -> FilterChip(selected=buffer==n,onClick={ buffer=n; save("downloads.buffer_kb",n.toString()) },label={ Text("$n KB") },enabled=!busy) } }
            Text("Buffers maiores reduzem operações de escrita, mas usam mais memória. A velocidade também depende da rede e do servidor.",style=MaterialTheme.typography.bodyMedium)
            DownloadSection("Opções por link")
            Text("As credenciais são específicas do link informado, armazenadas de forma cifrada. Salve antes de adicionar o download; para um download existente, pause e salve aqui para aplicá-los.",style=MaterialTheme.typography.bodyMedium)
            DownloadOption("Link do arquivo",Icons.Filled.Link)
            OutlinedTextField(url,{ url=it },label={ Text("Link do arquivo") },modifier=Modifier.fillMaxWidth())
            TextButton(enabled=!busy && url.isNotBlank(),onClick={ scope.launch {
                busy=true
                try { val p=withContext(Dispatchers.IO) { store.profile(url.trim()) }; user=p.optString("user"); password=p.optString("password"); cookie=p.optString("cookie"); referer=p.optString("referer"); message="Opções carregadas" }
                catch(_: Exception) { message="Não foi possível carregar este link" } finally { busy=false }
            } }) { Icon(Icons.Filled.FolderOpen,null,Modifier.size(20.dp));Spacer(Modifier.width(8.dp));Text("Carregar opções do link") }
            DownloadSection("Autenticação")
            DownloadOption("Usuário",Icons.Filled.Person)
            OutlinedTextField(user,{user=it},label={Text("Usuário HTTP Basic")},modifier=Modifier.fillMaxWidth())
            DownloadOption("Senha",Icons.Filled.Password)
            OutlinedTextField(password,{password=it},label={Text("Senha")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
            DownloadOption("Cookie da sessão",Icons.Filled.Cookie)
            OutlinedTextField(cookie,{cookie=it},label={Text("Cookie da sessão autorizada")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
            DownloadOption("Referer",Icons.Filled.Public)
            OutlinedTextField(referer,{referer=it},label={Text("Referer, se exigido")},modifier=Modifier.fillMaxWidth())
            TextButton(onClick={user="";password="";cookie="";referer=""}) { Icon(Icons.Filled.LockReset,null,Modifier.size(20.dp));Spacer(Modifier.width(8.dp));Text("Limpar autenticação") }
            Button(enabled=!busy && url.isNotBlank(),onClick={ scope.launch {
                busy=true
                try { withContext(Dispatchers.IO) {
                    val data=JSONObject().put("user",user).put("password",password).put("cookie",cookie).put("referer",referer)
                    store.saveProfile(url.trim(),data)
                    store.all().filter { it.state in setOf("ERROR","PAUSED") }.forEach { item ->
                        if(runCatching { store.secret(item).getString("url")==url.trim() }.getOrDefault(false)) {
                            val old=store.secret(item).optJSONObject("headers") ?: JSONObject()
                            val headers=old.keys().asSequence().filter {it.lowercase() !in setOf("authorization","cookie","referer")}.associateWith {old.getString(it)}+downloadProfileHeaders(data)
                            store.updateSource(item.id,url.trim(),headers,"","SHA-256",item.json.optString("destination"))
                        }
                    }
                }; DownloadScheduling.schedule(context); message="Opções salvas" }
                catch(e: Exception) { message=e.message ?: "Não foi possível salvar" } finally { busy=false }
            } }) { Icon(Icons.Filled.Save,null,Modifier.size(20.dp));Spacer(Modifier.width(8.dp));Text("Salvar opções do link") }
            if(message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DownloadSection(title: String) {
    HorizontalDivider(Modifier.padding(top = 12.dp))
    VexSectionLabel(title, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun DownloadOption(title: String,icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        Icon(icon,null,Modifier.size(22.dp));Text(title,style=MaterialTheme.typography.bodyLarge)
    }
}

internal fun downloadProfileHeaders(data: JSONObject): Map<String,String> = buildMap {
    data.optString("cookie").takeIf {it.isNotBlank()}?.let { put("Cookie",it) }
    data.optString("referer").takeIf {it.isNotBlank()}?.let { put("Referer",it) }
    data.optString("user").takeIf {it.isNotBlank()}?.let { user ->
        put("Authorization","Basic "+android.util.Base64.encodeToString("$user:${data.optString("password")}".toByteArray(),android.util.Base64.NO_WRAP))
    }
}
