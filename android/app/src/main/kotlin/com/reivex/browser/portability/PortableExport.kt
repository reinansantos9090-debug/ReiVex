package com.reivex.browser.portability

import android.util.JsonWriter
import java.io.StringWriter

enum class PortableExportSection(val title: String) {
    PROJECTS("Projetos"), TASKS("Tarefas"), NOTES("Notas e documentos"),
}

enum class PortableExportFormat(val extension: String, val mimeType: String) {
    JSON("json", "application/json"), CSV("csv", "text/csv"), TEXT("txt", "text/plain"),
}

/** Selected flat exports are human-readable, not restorable backups. */
object PortableExport {
    fun encode(snapshot: PortableSnapshot, section: PortableExportSection, format: PortableExportFormat): ByteArray {
        PortableBackupCodec.validate(snapshot)
        val canonical = snapshot.canonical()
        val projects = canonical.projects.associateBy { it.id }
        val header: List<String>
        val rows: List<List<String>>
        when (section) {
            PortableExportSection.PROJECTS -> {
                header = listOf("Nome", "Descrição", "Categoria", "Linguagem", "Tecnologia", "Repositório", "Site",
                    "Versão", "Situação", "Favorito", "Arquivado")
                rows = canonical.projects.map {
                    listOf(it.name, it.description, it.category, it.language, it.technology, it.repository,
                        it.website, it.version, it.status, if (it.favorite) "Sim" else "Não", if (it.archived) "Sim" else "Não")
                }
            }
            PortableExportSection.TASKS, PortableExportSection.NOTES -> {
                header = listOf("Projeto", "Tipo", "Título", "Texto", "Link", "Prioridade", "Situação", "Prazo")
                val kinds = if (section == PortableExportSection.TASKS) setOf("TASK") else setOf("NOTE", "DOC")
                rows = canonical.entries.filter { it.kind in kinds }.map {
                    listOf(projects.getValue(it.projectId).name, it.kind, it.title, it.body, it.url, it.priority,
                        it.status, it.deadline)
                }
            }
        }
        val content = if (format == PortableExportFormat.JSON) {
            val output = StringWriter()
            JsonWriter(output).use { writer ->
                writer.beginObject().name("format").value("reivex-report")
                    .name("version").value(1).name("section").value(section.name).name("records").beginArray()
                rows.forEach { row ->
                    writer.beginObject()
                    row.forEachIndexed { i, value -> writer.name(header[i]).value(value) }
                    writer.endObject()
                }
                writer.endArray().endObject()
            }
            output.toString()
        } else buildString {
            if (format == PortableExportFormat.CSV) {
                append(header.joinToString(",", transform = ::csvField)).append("\r\n")
                rows.forEach { append(it.joinToString(",", transform = ::csvField)).append("\r\n") }
            } else {
                appendLine(section.title)
                rows.forEach { row ->
                    appendLine()
                    row.forEachIndexed { i, value -> if (value.isNotEmpty()) appendLine("${header[i]}: $value") }
                }
            }
        }
        return content.toByteArray(Charsets.UTF_8).also {
            requirePortable(it.size <= PortableBackupCodec.MAX_BYTES, PortableBackupException.Reason.SIZE)
        }
    }

    private fun csvField(value: String): String {
        // Protect against spreadsheet formulas, including leading whitespace/control escapes.
        val guarded = if (value.firstOrNull() in setOf('\t', '\r', '\n') ||
            value.trimStart().firstOrNull() in setOf('=', '+', '-', '@', '＝', '＋', '－', '＠')
        ) "'$value" else value
        return "\"" + guarded.replace("\"", "\"\"") + "\""
    }
}
