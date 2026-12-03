package com.reivex.browser.github

import com.reivex.browser.activity.ActivityKind
import com.reivex.browser.activity.LocalActivityLog
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.reivex.browser.BuildConfig
import com.reivex.browser.R
import com.reivex.browser.projects.ProjectsStore
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import org.json.JSONObject
import java.io.IOException
import java.text.DateFormat
import java.util.Date

private enum class GithubList(val title: String, val envelope: String? = null) {
    INSTALLATIONS("Instalações", "installations"),
    REPOS("Repositórios", "repositories"),
    COMMITS("Commits"),
    BRANCHES("Branches"),
    PULLS("Pull requests"),
    ISSUES("Issues"),
    RELEASES("Releases"),
    RUNS("Execuções do Actions", "workflow_runs"),
    WORKFLOWS("Fluxos do Actions", "workflows"),
    JOBS("Jobs", "jobs"),
    REVIEWS("Revisões"),
    COMMENTS("Comentários"),
    CHECKS("Checks", "check_runs"),
    FILES("Arquivos"),
}

private data class GithubItem(
    val title: String,
    val subtitle: String = "",
    val url: String? = null,
    val unwrapped: Boolean = false,
    val action: (() -> Unit)? = null,
)

private data class GithubView(
    val title: String,
    val items: List<GithubItem>,
    val next: (suspend () -> GithubView)? = null,
    val actions: List<GithubItem> = emptyList(),
    val readMark: GithubReadMark? = null,
    val subtitle: String? = null,
    val sections: List<GithubSection> = emptyList(),
    val scrollState: LazyListState = LazyListState(),
)

private data class GithubSection(val title: String, val items: List<GithubItem>)

private data class GithubField(val name: String, val label: String, val max: Int, val optional: Boolean = false)

private data class GithubEdit(
    val title: String,
    val target: HttpUrl,
    val method: String,
    val fields: JSONObject,
    val input: String? = null,
    val repo: GithubRepo,
    val subject: String,
    val form: List<GithubField> = emptyList(),
    val note: String = "A alteração será enviada ao GitHub ao confirmar.",
)

@Composable
fun GithubScreen(
    onBack: () -> Unit,
    clientId: String = BuildConfig.REIVEX_GITHUB_APP_CLIENT_ID.takeIf(String::isNotBlank)
        ?: stringResource(R.string.reivex_github_app_client_id),
    projectRepository: String? = null,
) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val api = remember { GithubApi() }
    val publicDisk = remember(context.applicationContext) { GithubPublicCacheDisk(context) }
    val publicReads = remember(api, publicDisk) { GithubPublicReadCache(api, publicDisk) }
    val publicScopes = remember(publicReads) { mutableMapOf<String, GithubPublicScope>() }
    val id = clientId.trim().takeIf(::isGithubPublicClientId).orEmpty()
    val session = remember(context.applicationContext, id) { GithubSession(context, id, api) }
    val scope = rememberCoroutineScope()
    var account by remember(session) { mutableStateOf<GithubAccount?>(null) }
    var publicMode by remember(session) { mutableStateOf(false) }
    var accountReady by remember(session) { mutableStateOf(false) }
    var stack by remember(session) { mutableStateOf(emptyList<GithubView>()) }
    var deviceCode by remember(session) { mutableStateOf<GithubDeviceCode?>(null) }
    val repoPrefs = remember(context) { context.applicationContext.getSharedPreferences("reivex_github_public", 0) }
    var publicLinks by remember(repoPrefs) {
        mutableStateOf(repoPrefs.getStringSet("repositories", emptySet()).orEmpty()
            .mapNotNull { GithubRepo.parse(it) }.sortedBy { it.fullName.lowercase() }.take(50))
    }
    var linked by remember(session) { mutableStateOf(emptyList<GithubRepo>()) }
    fun updatePublic(repo: GithubRepo, add: Boolean) {
        val previous = publicLinks.filterNot { it.fullName.equals(repo.fullName, ignoreCase = true) }
        publicLinks = (if (add) listOf(repo) + previous else previous).take(50)
        repoPrefs.edit().putStringSet("repositories", publicLinks.mapTo(mutableSetOf(), GithubRepo::fullName)).apply()
    }
    var busy by remember(session) { mutableStateOf<Job?>(null) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    var manual by remember(projectRepository) { mutableStateOf(projectRepository.orEmpty()) }
    var compare by remember { mutableStateOf<GithubRepo?>(null) }
    var compareBase by remember { mutableStateOf("") }
    var compareHead by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<GithubEdit?>(null) }
    var input by remember { mutableStateOf("") }
    var form by remember { mutableStateOf(emptyMap<String, String>()) }
    var disconnect by remember { mutableStateOf(false) }
    var showAccount by rememberSaveable { mutableStateOf(false) }
    val overviewScroll = rememberLazyListState()
    val accountScroll = rememberLazyListState()
    var issueToLink by remember(session) { mutableStateOf<Pair<GithubRepo, Int>?>(null) }
    var projectNotice by remember(session) { mutableStateOf<String?>(null) }
    val isBusy = busy != null

    fun reset() {
        publicScopes.clear()
        stack = emptyList()
        linked = emptyList()
        compare = null
        edit = null
        issueToLink = null
        projectNotice = null
    }

    fun report(e: Exception) {
        error = when (e) {
            is GithubOAuthFailure, is GithubFailure -> e.message
            is IOException -> "Falha de conexão com o GitHub. Verifique sua internet."
            else -> "Não foi possível usar o GitHub. Tente novamente ou desconecte a conta deste aparelho."
        }
    }

    fun run(task: suspend () -> Unit) {
        if (busy != null) return
        error = null
        busy = scope.launch(start = CoroutineStart.LAZY) {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is GithubFailure && e.status == 401 && account != null && !publicMode) {
                    try {
                        session.disconnect()
                        account = null
                        reset()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        reset()
                    }
                }
                report(e)
            } finally {
                deviceCode = null
                busy = null
            }
        }
        busy?.start()
    }

    fun back() {
        if (isBusy) return
        error = null
        when {
            edit != null -> { edit = null; input = ""; form = emptyMap() }
            compare != null -> compare = null
            issueToLink != null -> issueToLink = null
            stack.isNotEmpty() -> stack = stack.dropLast(1)
            showAccount -> showAccount = false
            else -> onBack()
        }
    }

    fun push(view: GithubView) { stack = stack + view }

    fun authenticated(): Boolean = account != null && !publicMode
    suspend fun token(): String? = if (authenticated()) session.token() else null
    fun scopeFor(repo: GithubRepo?): GithubPublicScope? = repo?.let { publicScopes[it.fullName.lowercase()] }

    fun launchWeb(url: String) {
        val safe = GithubUrls.web(url) ?: return
        try { uri.openUri(safe) } catch (_: Exception) { error = "Nenhum navegador conseguiu abrir este link." }
    }

    fun GithubRepo.endpoint(vararg rest: String) = GithubUrls.api("repos", owner, name, *rest)

    fun paginated(url: HttpUrl): HttpUrl =
        url.newBuilder().setQueryParameter("per_page", "20").build()

    fun describeFile(value: JSONObject, stamp: GithubReadMark?): GithubItem {
        val patch = value.optString("patch").takeIf { !value.isNull("patch") && it.isNotBlank() }
        val summary = "${value.optString("status")} · +${value.optInt("additions")} / −${value.optInt("deletions")}"
        return GithubItem(value.optString("filename"), summary) {
            val clipped = patch?.take(24_000)
            push(GithubView(
                "Diff unificado",
                listOf(GithubItem(value.optString("filename"), buildString {
                    append(summary)
                    append("\n\n")
                    if (clipped == null) append("O GitHub não disponibilizou o patch. O arquivo pode ser binário ou grande.")
                    else append("O GitHub pode limitar o patch retornado.\n\n").append(clipped)
                    if (clipped != patch) append("\n\nPrévia limitada no ReiVex.")
                }, value.optString("blob_url"), unwrapped = true)),
                readMark = stamp,
            ))
        }
    }

    fun confirm(change: GithubEdit) { input = ""; form = emptyMap(); edit = change }

    lateinit var list: suspend (HttpUrl, GithubList, GithubRepo?) -> GithubView
    lateinit var openRepo: suspend (GithubRepo) -> Unit
    list = { url, kind, repo ->
        val read = publicReads.page(url, token(), scopeFor(repo), kind.envelope)
        val page = read.value
        GithubView(
            kind.title,
            page.items.filterNot { kind == GithubList.ISSUES && it.has("pull_request") }.map { value ->
                val number = value.optInt("number")
                val web = value.optString("html_url")
                val login = value.optJSONObject("user")?.optString("login").orEmpty()
                when (kind) {
                    GithubList.INSTALLATIONS -> GithubItem(
                        value.optJSONObject("account")?.optString("login").orEmpty(),
                        "Instalação ${value.optLong("id")}", web
                    ) {
                        run {
                            push(list(paginated(GithubUrls.api(
                                "user", "installations", value.getLong("id").toString(), "repositories"
                            )), GithubList.REPOS, null))
                        }
                    }
                    GithubList.REPOS -> GithubItem(value.optString("full_name"),
                        if (value.optBoolean("private")) "Privado" else "Público", web
                    ) {
                        GithubRepo.parse(value.optString("full_name"))?.let { selected ->
                            run { openRepo(selected) }
                        }
                    }
                    GithubList.FILES -> describeFile(value, read.mark)
                    GithubList.BRANCHES -> {
                        val name = value.getString("name")
                        GithubItem(name, value.optJSONObject("commit")?.optString("sha").orEmpty()) {
                            checkNotNull(repo)
                            run {
                                val source = paginated(repo.endpoint("commits")).newBuilder()
                                    .addQueryParameter("sha", name).build()
                                push(list(source, GithubList.COMMITS, repo).copy(title = "Commits · $name"))
                            }
                        }
                    }
                    GithubList.COMMITS -> {
                        val sha = value.getString("sha")
                        val commit = value.optJSONObject("commit")
                        val author = commit?.optJSONObject("author")
                        GithubItem(commit?.optString("message").orEmpty().lineSequence().first(),
                            listOf(sha.take(12), author?.optString("name"), author?.optString("date")).joinToString(" · "), web
                        ) {
                            checkNotNull(repo)
                            run {
                                val saved = publicReads.json(repo.endpoint("commits", sha), token(), scopeFor(repo))
                                val full = saved.value
                                push(GithubView("Commit ${sha.take(12)}",
                                    listOf(GithubItem(sha,
                                        full.optJSONObject("commit")?.optString("message").orEmpty(), web),
                                        GithubItem("Arquivos", "A lista do GitHub pode estar incompleta.")) +
                                        full.arrayObjects("files").map { describeFile(it, saved.mark) }, readMark = saved.mark))
                            }
                        }
                    }
                    GithubList.PULLS, GithubList.ISSUES -> {
                        val title = "#$number · ${value.optString("title")}"
                        val state = value.optString("state")
                        GithubItem(title, "$state · $login", web) {
                            checkNotNull(repo)
                            val isPull = kind == GithubList.PULLS
                            val path = if (isPull) "pulls" else "issues"
                            val n = number.toString()
                            val actions = mutableListOf(
                                GithubItem("Comentários") {
                                    run { push(list(paginated(repo.endpoint("issues", n, "comments")), GithubList.COMMENTS, repo)) }
                                }
                            )
                            if (isPull) {
                                actions += GithubItem("Revisões") {
                                    run { push(list(paginated(repo.endpoint("pulls", n, "reviews")), GithubList.REVIEWS, repo)) }
                                }
                                actions += GithubItem("Arquivos alterados") {
                                    run { push(list(paginated(repo.endpoint("pulls", n, "files")), GithubList.FILES, repo)) }
                                }
                                value.optJSONObject("head")?.optString("sha")?.takeIf(String::isNotBlank)?.let { sha ->
                                    actions += GithubItem("Checks") {
                                        run { push(list(paginated(repo.endpoint("commits", sha, "check-runs")), GithubList.CHECKS, repo)) }
                                    }
                                }
                            }
                            if (!isPull && number > 0 && read.mark?.offline == false) {
                                actions += GithubItem("Vincular a projeto local") {
                                    projectNotice = null
                                    issueToLink = repo to number
                                }
                            }
                            val assignees = if (isPull) emptyList() else value.arrayObjects("assignees")
                                .take(10).map { it.optString("login") }.filter { it.isNotBlank() }
                            val details = if (isPull) "$state · $login" else
                                "$state · $login · " + if (assignees.isEmpty()) "Sem responsável" else
                                    assignees.joinToString { "@$it" }
                            if (authenticated()) {
                                actions += GithubItem("Adicionar comentário") {
                                    confirm(GithubEdit("Adicionar comentário", repo.endpoint("issues", n, "comments"),
                                        "POST", JSONObject(), "body", repo, "#$number"))
                                }
                                if (isPull && state == "open") {
                                    actions += GithubItem("Editar título da PR") {
                                        confirm(GithubEdit("Editar título da PR", repo.endpoint("pulls", n),
                                            "PATCH", JSONObject(), "title", repo, "#$number"))
                                    }
                                    actions += GithubItem("Editar descrição da PR") {
                                        confirm(GithubEdit("Editar descrição da PR", repo.endpoint("pulls", n),
                                            "PATCH", JSONObject(), "body", repo, "#$number"))
                                    }
                                    actions += GithubItem("Solicitar revisores") {
                                        confirm(GithubEdit("Solicitar revisores", repo.endpoint("pulls", n, "requested_reviewers"),
                                            "POST", JSONObject(), repo = repo, subject = "#$number",
                                            form = listOf(GithubField("reviewers", "Usuários separados por vírgulas", 256, true),
                                                GithubField("team_reviewers", "Equipes (slugs) separadas por vírgulas", 256, true)),
                                            note = "O GitHub pode enviar uma notificação aos revisores escolhidos."))
                                    }
                                }
                                actions += GithubItem("Adicionar rótulos") {
                                    confirm(GithubEdit("Adicionar rótulos", repo.endpoint("issues", n, "labels"),
                                        "POST", JSONObject(), repo = repo, subject = "#$number",
                                        form = listOf(GithubField("labels", "Rótulos existentes, separados por vírgulas", 256))))
                                }
                                if (!isPull) {
                                    actions += GithubItem("Editar título") {
                                        confirm(GithubEdit("Editar título", repo.endpoint(path, n),
                                            "PATCH", JSONObject(), "title", repo, "#$number"))
                                    }
                                    actions += GithubItem("Editar descrição") {
                                        confirm(GithubEdit("Editar descrição", repo.endpoint(path, n),
                                            "PATCH", JSONObject(), "body", repo, "#$number"))
                                    }
                                    val target = if (state == "open") "closed" else "open"
                                    val label = if (target == "closed") "Fechar issue" else "Reabrir issue"
                                    actions += GithubItem(label) {
                                        confirm(GithubEdit(label, repo.endpoint(path, n),
                                            "PATCH", JSONObject().put("state", target), repo = repo, subject = "#$number"))
                                    }
                                }
                            }
                            push(GithubView(title,
                                listOf(GithubItem(details,
                                    value.optString("body").takeIf { !value.isNull("body") }.orEmpty(), web)),
                                actions = actions, readMark = read.mark))
                        }
                    }
                    GithubList.RELEASES -> GithubItem(
                        value.optString("name").takeIf { !value.isNull("name") && it.isNotBlank() }
                            ?: value.optString("tag_name"),
                        "${value.optString("tag_name")} · ${value.optString("published_at")}", web
                    )
                    GithubList.RUNS -> GithubItem(value.optString("name"),
                        listOf(value.optString("head_branch"), value.optString("status"), value.optString("conclusion"),
                            value.optString("run_started_at")).filter { it.isNotBlank() && it != "null" }.joinToString(" · "), web) {
                        checkNotNull(repo)
                        run {
                            val id = value.getLong("id")
                            push(list(paginated(repo.endpoint("actions", "runs", id.toString(), "jobs")), GithubList.JOBS, repo))
                        }
                    }
                    GithubList.JOBS -> {
                        val name = value.optString("name")
                        val description = listOf(value.optString("status"), value.optString("conclusion"),
                            value.optString("started_at"), value.optString("completed_at"))
                            .filter { it.isNotBlank() && it != "null" }.joinToString(" · ")
                        val jobId = value.getLong("id")
                        val showLog: (() -> Unit)? = if (authenticated()) {
                            {
                                run {
                                    val preview = api.jobLog(checkNotNull(repo), jobId, session.token())
                                    push(GithubView("Prévia do log", listOf(GithubItem(name, buildString {
                                        append("Ocultação parcial de credenciais conhecidas. Não compartilhe sem revisar.\n\n")
                                        append(preview.text.ifBlank { "O GitHub retornou um log vazio." })
                                        if (preview.truncated) append("\n\nPrévia limitada. Abra o log completo no GitHub.")
                                    }, web, unwrapped = true))))
                                }
                            }
                        } else null
                        GithubItem(name, description, web, action = showLog)
                    }
                    GithubList.WORKFLOWS -> {
                        val state = value.optString("state")
                        val path = value.optString("path")
                        val workflowName = value.optString("name")
                        val validate: (() -> Unit)? = if (authenticated() && state == "active" &&
                            Regex("""[.]github/workflows/[A-Za-z0-9_.-]+[.]ya?ml""").matches(path)) {
                            {
                                val selected = checkNotNull(repo)
                                run {
                                    val file = api.json(selected.endpoint(*listOf("contents").plus(path.split('/')).toTypedArray()), token())
                                    val yaml = if (file.optString("encoding") == "base64" && file.optInt("size") in 1..65_536) {
                                        Base64.decode(file.getString("content"), Base64.DEFAULT).decodeToString()
                                    } else ""
                                    if (!GithubWriteFields.isManualWorkflow(yaml)) throw GithubFailure(
                                        422, "A execução manual (workflow_dispatch) não pôde ser confirmada no arquivo. Abra o workflow no GitHub."
                                    )
                                    confirm(GithubEdit("Executar workflow", selected.endpoint("actions", "workflows",
                                        value.getLong("id").toString(), "dispatches"), "POST", JSONObject(),
                                        repo = selected, subject = workflowName,
                                        form = listOf(GithubField("ref", "Branch ou tag", 255),
                                            GithubField("inputs", "Inputs em JSON, se necessários", 4096, true)),
                                        note = "A execução usa o workflow existente e pode consumir minutos de Actions. Não inclua segredos."))
                                }
                            }
                        } else null
                        GithubItem(workflowName, "$state · $path", web, action = validate)
                    }
                    GithubList.REVIEWS, GithubList.COMMENTS -> GithubItem(
                        listOf(login, value.optString("state")).filter(String::isNotBlank).joinToString(" · "),
                        value.optString("body").takeIf { !value.isNull("body") }.orEmpty(), web
                    )
                    GithubList.CHECKS -> GithubItem(value.optString("name"),
                        "${value.optString("status")} · ${value.optString("conclusion")}", web)
                }
            },
            page.next?.let { next -> suspend { list(next, kind, repo) } },
            readMark = read.mark,
            subtitle = repo?.fullName,
        )
    }

    openRepo = { requested ->
        val bearer = token()
        val read = publicReads.repository(requested, requested.endpoint(), bearer)
        val value = read.value
        val repo = GithubRepo.parse(value.getString("full_name")) ?: requested
        if (bearer == null && value.optBoolean("private", true)) {
            throw GithubFailure(403, "Conecte sua conta para consultar repositórios privados.")
        }
        if (bearer == null) GithubPublicScope.from(requested, value)?.let { publicScopes[repo.fullName.lowercase()] = it }
        val branch = value.optString("default_branch")
        val web = value.optString("html_url")
        fun item(label: String, category: GithubList, path: String, vararg query: Pair<String, String>) =
            GithubItem(label) {
                val url = paginated(repo.endpoint(*path.split('/').toTypedArray())).newBuilder().apply {
                    query.forEach { (key, value) -> addQueryParameter(key, value) }
                }.build()
                run { push(list(url, category, repo)) }
            }
        val sections = listOf(
            GithubSection("Código", listOf(
                item("Commits · $branch", GithubList.COMMITS, "commits", "sha" to branch),
                item("Branches", GithubList.BRANCHES, "branches"),
                GithubItem("Comparar refs", "Branches, tags ou hashes") {
                    compareBase = branch
                    compareHead = ""
                    compare = repo
                },
            )),
            GithubSection("Colaboração", listOf(
                item("Pull requests abertas", GithubList.PULLS, "pulls", "state" to "open"),
                item("Pull requests fechadas", GithubList.PULLS, "pulls", "state" to "closed"),
                item("Issues abertas", GithubList.ISSUES, "issues", "state" to "open"),
                item("Issues fechadas", GithubList.ISSUES, "issues", "state" to "closed"),
            )),
            GithubSection("Entregas e automação", listOf(
                item("Releases", GithubList.RELEASES, "releases"),
                item("Execuções do Actions", GithubList.RUNS, "actions/runs"),
                item("Fluxos do Actions", GithubList.WORKFLOWS, "actions/workflows"),
            )),
        )
        val choices = mutableListOf(
            GithubItem(when {
                value.optBoolean("private", true) -> if (repo in linked) "Desvincular da sessão" else "Vincular nesta sessão"
                publicLinks.any { it.fullName.equals(repo.fullName, ignoreCase = true) } -> "Remover vínculo público"
                else -> "Salvar vínculo público"
            }) {
                if (value.optBoolean("private", true)) {
                    val add = repo !in linked
                    linked = if (add) linked + repo else linked - repo
                } else {
                    updatePublic(repo, publicLinks.none { it.fullName.equals(repo.fullName, ignoreCase = true) })
                }
                error = null
                stack = emptyList()
            },
        )
        if (authenticated()) choices += GithubItem("Criar issue") {
            confirm(GithubEdit("Criar issue", repo.endpoint("issues"), "POST",
                JSONObject(), "title", repo, "nova issue"))
        }
        if (authenticated()) choices += GithubItem("Criar pull request") {
            confirm(GithubEdit("Criar pull request", repo.endpoint("pulls"), "POST", JSONObject(),
                repo = repo, subject = "nova pull request",
                form = listOf(GithubField("title", "Título", 256),
                    GithubField("head", "Branch de origem (já publicada)", 255),
                    GithubField("base", "Branch de destino", 255),
                    GithubField("body", "Descrição", 8000, true)),
                note = "Só abre uma PR entre branches existentes. Não envia commits nem mescla."))
        }
        push(GithubView(repo.fullName,
            listOf(GithubItem(
                if (authenticated()) "Consulta autenticada (sem cache)" else "Consulta pública",
                value.optString("description").takeIf { !value.isNull("description") }.orEmpty(),
                web
            )),
            actions = choices,
            readMark = read.mark,
            subtitle = branch.takeIf(String::isNotBlank)?.let { "Branch padrão: $it" },
            sections = sections,
        ))
    }

    LaunchedEffect(session) {
        try { account = session.storedAccount() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { report(e) }
        finally { accountReady = true }
    }
    LaunchedEffect(projectRepository) {
        if (projectRepository != null && stack.isEmpty()) showAccount = false
    }
    BackHandler(stack.isNotEmpty() || showAccount || isBusy || edit != null || compare != null || issueToLink != null) {
        back()
    }

    val shown = stack.lastOrNull()
    val change = edit
    val comparisonRepo = compare
    val issue = issueToLink
    val accountLabel = when {
        !accountReady -> "Lendo sessão…"
        account == null -> "Sem conta · leitura pública"
        publicMode -> "Modo público · conta @${account?.login} não usada"
        else -> "Conta: @${account?.login}"
    }
    val title = when {
        change != null -> change.title
        comparisonRepo != null -> "Comparar referências"
        issue != null -> "Vincular issue #${issue.second}"
        shown != null -> shown.title
        showAccount -> "Conta GitHub"
        else -> "GitHub"
    }
    val subtitle = when {
        change != null -> change.repo.fullName
        comparisonRepo != null -> comparisonRepo.fullName
        issue != null -> issue.first.fullName
        shown != null -> shown.subtitle
        showAccount -> "Conexão e dados locais"
        else -> "Repositórios e desenvolvimento"
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader(title, subtitle, onBack = ::back)
        if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        when {
            change != null -> {
                GithubForm {
                    GithubFeedback(error)
                    VexSectionLabel("Revisar e confirmar", "@${account?.login} · ${change.subject}")
                    Text(change.note, style = MaterialTheme.typography.bodyLarge)
                    change.input?.let {
                        OutlinedTextField(input, { input = it.take(if (change.input == "title") 256 else 8000) },
                            modifier = Modifier.fillMaxWidth(), singleLine = change.input == "title",
                            label = { Text(if (change.input == "title") "Novo título" else "Texto") })
                    }
                    change.form.forEach { field ->
                        OutlinedTextField(form[field.name].orEmpty(),
                            { form = form + (field.name to it.take(field.max)) },
                            modifier = Modifier.fillMaxWidth(), label = { Text(field.label) },
                            singleLine = field.name !in setOf("body", "inputs"))
                    }
                    if (form["inputs"]?.isNotBlank() == true && GithubWriteFields.inputs(form["inputs"].orEmpty()) == null) {
                        Text("Inputs precisam ser um objeto JSON com valores simples.", color = MaterialTheme.colorScheme.error)
                    }
                    val fields = GithubWriteFields.payload(change.fields, change.form.map { it.name to it.optional }, form)
                    Button(enabled = !isBusy && authenticated() && fields != null &&
                        (change.input == null || input.isNotBlank()), onClick = {
                        val validated = checkNotNull(fields)
                        change.input?.let { validated.put(it, input.trim()) }
                        run {
                            api.change(change.target, session.token(), change.method, validated)
                            edit = null
                            input = ""
                            form = emptyMap()
                            LocalActivityLog.record(context, ActivityKind.GITHUB, "GitHub confirmou: " + change.title)
                            stack = emptyList()
                            push(GithubView("Alteração enviada", listOf(GithubItem(change.title, change.repo.fullName))))
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Confirmar envio") }
                    TextButton(enabled = !isBusy, onClick = ::back, modifier = Modifier.fillMaxWidth()) { Text("Cancelar") }
                }
            }
            comparisonRepo != null -> {
                GithubForm {
                    GithubFeedback(error)
                    VexSectionLabel("Branches, tags ou hashes", "Escolha a referência base e a que deseja comparar.")
                    OutlinedTextField(compareBase, { compareBase = it.take(255) }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Ref base") }, singleLine = true)
                    OutlinedTextField(compareHead, { compareHead = it.take(255) }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Ref para comparar") }, singleLine = true)
                    Button(enabled = !isBusy && compareBase.isNotBlank() && compareHead.isNotBlank(), onClick = {
                        val base = compareBase.trim()
                        val head = compareHead.trim()
                        run {
                            val read = publicReads.json(comparisonRepo.endpoint("compare", "$base...$head"),
                                token(), scopeFor(comparisonRepo))
                            val comparison = read.value
                            val coverage = "${comparison.optInt("total_commits")} commits informados. O GitHub pode limitar arquivos e patches."
                            compare = null
                            push(GithubView("Comparação", listOf(GithubItem("$base…$head", coverage,
                                comparison.optString("html_url"))) + comparison.arrayObjects("files").map { describeFile(it, read.mark) },
                                readMark = read.mark, subtitle = comparisonRepo.fullName))
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Comparar") }
                    TextButton(onClick = { if (isBusy) busy?.cancel() else back() }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (isBusy) "Cancelar solicitação" else "Cancelar")
                    }
                }
            }
            issue != null -> {
                val (repo, number) = issue
                val store = remember(context.applicationContext) { ProjectsStore.get(context) }
                val projects by store.loadedProjects.collectAsStateWithLifecycle()
                val failed by store.loadFailed.collectAsStateWithLifecycle()
                var query by remember(repo, number) { mutableStateOf("") }
                var selected by remember(repo, number) { mutableStateOf<String?>(null) }
                val active = remember(projects, query) {
                    projects.orEmpty().filter { !it.archived && it.name.contains(query.trim(), ignoreCase = true) }
                }
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item("intro") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            GithubFeedback(error)
                            VexSectionLabel("Projetos ativos", "Vincula apenas o link público. Não altera o GitHub.")
                            if (!failed && projects != null) OutlinedTextField(query, { query = it.take(120); selected = null },
                                label = { Text("Buscar projeto ativo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (failed) item("error") {
                        VexEmptyState("Projetos indisponíveis", "Não foi possível carregar os projetos.", action = {
                            TextButton(onClick = { scope.launch { store.refresh() } }) { Text("Tentar novamente") }
                        })
                    } else if (projects == null) item("loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    else if (active.isEmpty()) item("empty") {
                        VexEmptyState("Nenhum projeto ativo encontrado", "Ajuste a pesquisa ou crie um projeto para vincular a issue.")
                    }
                    items(active, key = { "project:${it.id}" }) { project ->
                        Surface(onClick = { selected = project.id }, enabled = !isBusy, modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                            Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                RadioButton(selected = selected == project.id, onClick = null)
                                Text(project.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
                Button(enabled = !isBusy && !failed && active.any { it.id == selected }, onClick = {
                    val projectId = selected ?: return@Button
                    run {
                        projectNotice = try {
                            if (store.linkGithubIssue(projectId, repo, number)) "Issue vinculada em Projetos, na seção de links."
                            else "Esse projeto já tem o link da issue."
                        } catch (_: IllegalArgumentException) {
                            "O projeto não está mais ativo. Selecione outro projeto."
                        }
                        issueToLink = null
                    }
                }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { Text("Vincular") }
            }
            shown != null -> {
                LazyColumn(state = shown.scrollState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (error != null || projectNotice != null || isBusy) item("feedback") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            GithubFeedback(error)
                            projectNotice?.let { notice ->
                                VexSectionLabel("Vínculo local", notice)
                                TextButton(onClick = { projectNotice = null }) { Text("Fechar aviso") }
                            }
                            if (isBusy) TextButton(onClick = { busy?.cancel() }) { Text("Cancelar solicitação") }
                        }
                    }
                    shown.readMark?.let { stamp ->
                        item("github-read-mark") {
                            val date = remember(stamp.checkedAt) { DateFormat.getDateTimeInstance(DateFormat.SHORT,
                                DateFormat.SHORT).format(Date(stamp.checkedAt)) }
                            Text(if (stamp.offline) "Cópia pública salva em $date · pode estar desatualizada"
                                else "Consulta pública em $date",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (shown.items.isEmpty() && shown.sections.isEmpty()) item("empty") {
                        VexEmptyState("Nenhum item disponível", if (shown.next == null) "Não há resultados para esta consulta."
                            else "Você pode carregar a página seguinte.")
                    }
                    items(shown.items) { entry -> GithubRow(entry, isBusy, ::launchWeb) }
                    shown.sections.forEach { section ->
                        item("group:${section.title}") { VexSectionLabel(section.title) }
                        items(section.items) { entry -> GithubRow(entry, isBusy, ::launchWeb) }
                    }
                    if (shown.actions.isNotEmpty()) item("actions") { VexSectionLabel("Ações") }
                    items(shown.actions) { entry -> GithubRow(entry, isBusy, ::launchWeb) }
                    shown.next?.let { next ->
                        item("next") {
                            OutlinedButton(enabled = !isBusy, onClick = {
                                run {
                                    val following = next()
                                    stack = stack.dropLast(1) + shown.copy(
                                        items = shown.items + following.items, next = following.next,
                                        readMark = shown.readMark?.combine(following.readMark) ?: following.readMark)
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Carregar mais") }
                        }
                    }
                }
            }
            showAccount -> {
                LazyColumn(state = accountScroll, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item("account") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            GithubFeedback(error)
                            VexSectionLabel("Conexão", accountLabel)
                            deviceCode?.let { code ->
                                Text("Abra o GitHub e digite este código para autorizar. Não compartilhe o código.")
                                SelectionContainer { Text(code.userCode, style = MaterialTheme.typography.headlineSmall) }
                                TextButton(onClick = { launchWeb(code.verificationUrl) }) { Text("Abrir github.com/login/device") }
                            }
                            if (isBusy) TextButton(onClick = { busy?.cancel() }) { Text("Cancelar solicitação") }
                            if (account == null) {
                                if (id.isNotEmpty()) {
                                    Button(enabled = accountReady && !isBusy, onClick = {
                                        run {
                                            val code = api.start(id)
                                            deviceCode = code
                                            account = session.login(code)
                                            reset()
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) { Text("Conectar conta GitHub") }
                                } else {
                                    Text("Conexão indisponível neste APK: falta configurar o Client ID público da GitHub App.")
                                }
                                if (error != null && id.isNotEmpty()) TextButton(enabled = !isBusy,
                                    onClick = { disconnect = true }) { Text("Limpar sessão neste aparelho") }
                            } else {
                                GithubRow(GithubItem(if (publicMode) "Voltar à conta" else "Consultar em modo público") {
                                    publicMode = !publicMode
                                    reset()
                                }, isBusy, ::launchWeb)
                                if (!publicMode) GithubRow(GithubItem("Instalações", "Repositórios com acesso autorizado") {
                                    run { push(list(paginated(GithubUrls.api("user", "installations")), GithubList.INSTALLATIONS, null)) }
                                }, isBusy, ::launchWeb)
                                TextButton(enabled = !isBusy, onClick = { disconnect = true }) { Text("Desconectar") }
                            }
                        }
                    }
                    item("public-cache") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            HorizontalDivider()
                            VexSectionLabel("Cache público", "A consulta offline usa apenas leituras públicas guardadas por até 7 dias.")
                            TextButton(enabled = accountReady && !isBusy, onClick = {
                                run { publicDisk.clear(); publicScopes.clear() }
                            }) { Text("Limpar cache público") }
                        }
                    }
                }
            }
            else -> {
                LazyColumn(state = overviewScroll, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item("open") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            GithubFeedback(error)
                            if (isBusy) TextButton(onClick = { busy?.cancel() }) { Text("Cancelar solicitação") }
                            GithubRow(GithubItem("Conta e conexão", accountLabel) { showAccount = true }, isBusy, ::launchWeb)
                            VexSectionLabel("Abrir repositório", "Digite o proprietário e o nome.")
                            OutlinedTextField(manual, { manual = it.take(140) }, label = { Text("Repositório (dono/nome)") },
                                singleLine = true, modifier = Modifier.fillMaxWidth())
                            Button(enabled = accountReady && !isBusy && GithubRepo.parse(manual) != null, onClick = {
                                GithubRepo.parse(manual)?.let { selected -> run { openRepo(selected) } }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Abrir repositório") }
                        }
                    }
                    item("public-links") { VexSectionLabel("Repositórios públicos salvos") }
                    if (publicLinks.isEmpty()) item("empty-public") {
                        VexEmptyState("Nenhum repositório público salvo", "Abra um repositório público e salve o vínculo nas ações.")
                    }
                    items(publicLinks, key = { "public:${it.fullName}" }) { repo ->
                        Column {
                            GithubRow(GithubItem(repo.fullName, action = { run { openRepo(repo) } }),
                                isBusy || !accountReady, ::launchWeb)
                            TextButton(enabled = !isBusy, onClick = { updatePublic(repo, false) }) { Text("Remover vínculo") }
                        }
                    }
                    if (linked.isNotEmpty()) item("private-links") { VexSectionLabel("Vinculados nesta sessão") }
                    items(linked, key = { "session:${it.fullName}" }) { repo ->
                        GithubRow(GithubItem(repo.fullName, action = { run { openRepo(repo) } }), isBusy, ::launchWeb)
                    }
                }
            }
        }
    }

    if (disconnect) AlertDialog(
        onDismissRequest = { disconnect = false },
        title = { Text("Desconectar neste aparelho?") },
        text = { Text("Isso encerra a sessão e remove os vínculos privados temporários. Os vínculos públicos salvos permanecem. Para revogar a autorização, use as configurações da conta no GitHub.") },
        confirmButton = {
            TextButton(onClick = {
                disconnect = false
                run { session.disconnect(); account = null; publicMode = false; reset() }
            }) { Text("Desconectar") }
        },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text("Cancelar") } },
    )
}

@Composable
private fun GithubForm(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

@Composable
private fun GithubFeedback(error: String?) {
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun GithubRow(item: GithubItem, busy: Boolean, open: (String) -> Unit) {
    val web = item.url?.let(GithubUrls::web)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (item.action != null) {
            Surface(onClick = item.action, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.heightIn(min = 56.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        if (item.subtitle.isNotBlank()) Text(item.subtitle, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary)
                }
            }
        } else {
            Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                    if (item.subtitle.isNotBlank()) {
                        if (item.unwrapped) {
                            SelectionContainer {
                                Text(item.subtitle, modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                            }
                        } else Text(item.subtitle, style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (web != null) TextButton(enabled = !busy, onClick = { open(web) }) { Text("Abrir no GitHub") }
    }
}
