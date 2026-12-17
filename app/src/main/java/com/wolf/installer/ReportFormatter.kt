package com.wolf.installer

/** Formata o relatório do fluxo para o log da UI (✅/❌/⏭, pt-BR). */
object ReportFormatter {
    fun format(reports: List<StepReport>): String = reports.joinToString("\n") { r ->
        val icon = when {
            r.skipped -> "⏭"
            r.success -> "✅"
            else -> "❌"
        }
        "$icon ${r.name}" + if (r.detail.isNotEmpty()) " — ${r.detail}" else ""
    }
}