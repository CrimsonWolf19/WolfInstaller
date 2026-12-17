package com.wolf.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportFormatterTest {

    @Test
    fun `✅ ❌ ⏭ por passo com detalhe`() {
        val reports = listOf(
            StepReport("connect", true, "connected to 192.168.2.103:5555"),
            StepReport("install", false, "INSTALL_FAILED_VERSION_DOWNGRADE"),
            StepReport("ritual:overlay", false, "pulado (não instalado)", skipped = true),
        )
        val text = ReportFormatter.format(reports)
        assertTrue(text.contains("✅ connect — connected to 192.168.2.103:5555"))
        assertTrue(text.contains("❌ install — INSTALL_FAILED_VERSION_DOWNGRADE"))
        assertTrue(text.contains("⏭ ritual:overlay — pulado (não instalado)"))
    }

    @Test
    fun `sem detalhe não emite travessão`() {
        val text = ReportFormatter.format(listOf(StepReport("connect", true, "")))
        assertEquals("✅ connect", text)
    }
}