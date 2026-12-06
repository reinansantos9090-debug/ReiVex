package com.reivex.browser.projects

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class ProjectActivityPeriod(val days: Int) { WEEK(7), MONTH(30) }

internal data class ProjectActivityRank(
    val projectId: String,
    val name: String,
    val createdCount: Int,
    val completedCount: Int,
    val statuses: List<Int>,
) {
    val eventCount get() = createdCount + completedCount
    val pendingTasks get() = statuses.sum() - statuses[TaskStatus.DONE.ordinal]
}

internal sealed interface ProjectActivityRankingState {
    data object Loading : ProjectActivityRankingState
    data object Failed : ProjectActivityRankingState
    data class Ready(val rows: List<ProjectActivityRank>) : ProjectActivityRankingState
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProjectActivityRanking(
    state: ProjectActivityRankingState,
    days: Int,
    onPeriod: (Int) -> Unit,
    onReload: () -> Unit,
    onOpen: (String) -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Projetos mais ativos", style = MaterialTheme.typography.titleMedium)
            Text("Até 5 projetos não arquivados, por tarefas criadas e conclusões com data registrada. Não depende dos filtros da lista.",
                style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProjectActivityPeriod.entries.forEach { period ->
                    FilterChip(selected = days == period.days, onClick = { onPeriod(period.days) },
                        label = { Text("${period.days} dias") })
                }
            }
            when (state) {
                ProjectActivityRankingState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                ProjectActivityRankingState.Failed -> {
                    Text("Não foi possível carregar a atividade local.")
                    TextButton(onClick = onReload) { Text("Tentar novamente") }
                }
                is ProjectActivityRankingState.Ready -> {
                    if (state.rows.isEmpty()) Text("Nenhuma atividade de tarefas no período.")
                    state.rows.forEachIndexed { index, row ->
                        TextButton(onClick = { onOpen(row.projectId) }) { Text("${index + 1}. ${row.name}") }
                        Text("No período: ${row.createdCount} criadas · ${row.completedCount} concluídas",
                            style = MaterialTheme.typography.bodySmall)
                        val status = TaskStatus.entries.mapIndexedNotNull { i, item ->
                            row.statuses[i].takeIf { it > 0 }?.let { "${item.label}: $it" }
                        }.joinToString(" · ")
                        Text("Status atuais: ${row.pendingTasks} pendentes · $status", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
