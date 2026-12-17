package com.wolf.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallerFlowTest {

    private val wolfDump = """
        versionCode=35
        required permissions:
          U 0: android.permission.READ_LOGS
    """.trimIndent()

    private fun wolfFake(installOk: Boolean = true, connectErr: String? = null) = FakeAdbSession(
        connectError = connectErr,
        installResult = InstallOutcome(success = installOk, reason = if (installOk) "" else "INSTALL_FAILED_VERSION_DOWNGRADE"),
        shellOutputs = mapOf(
            "dumpsys package ${InstallerDefaults.WOLF_PACKAGE}" to wolfDump,
            "grep -iE '1F90|1F91' /proc/net/tcp6" to "0.0.0.0:1F90 0.0.0.0:1F91",
            "dumpsys accessibility" to "services: com.gustavo.floatinghub.test/com.crimson.float2.service.HubAccessibilityService",
        ),
    )

    private fun runWolf(fake: FakeAdbSession) =
        InstallerFlow(fake).run("192.168.2.103", 5555, "/sdcard/wolf.apk") { InstallerDefaults.WOLF_PACKAGE }

    @Test
    fun `wolf completo — todos os passos com sucesso e ritual emitido`() {
        val fake = wolfFake()
        val reports = runWolf(fake)
        assertTrue(reports.all { it.success && !it.skipped })
        // ritual comandos no device
        assertTrue(fake.shellCommands.any { it.startsWith("appops set ${InstallerDefaults.WOLF_PACKAGE} SYSTEM_ALERT_WINDOW") })
        assertTrue(fake.shellCommands.any { it.contains("enabled_accessibility_services") })
        assertTrue(fake.shellCommands.any { it.contains("accessibility_enabled 1") })
        assertTrue(fake.shellCommands.any { it.contains("am start") })
        // grant genérico da permissão declarada
        assertTrue(fake.shellCommands.contains("pm grant ${InstallerDefaults.WOLF_PACKAGE} android.permission.READ_LOGS"))
        // validação de versionCode presente no relatório
        assertTrue(reports.any { it.name == "validação:versionCode" && it.detail.contains("35") })
    }

    @Test
    fun `install falha — passos seguintes pulados, sem ritual`() {
        val fake = wolfFake(installOk = false)
        val reports = runWolf(fake)
        val install = reports.first { it.name == "install" }
        assertFalse(install.success)
        assertEquals("INSTALL_FAILED_VERSION_DOWNGRADE", install.detail)
        assertTrue(reports.all { it.name == "connect" || it.name == "install" || it.skipped })
        assertTrue(fake.shellCommands.none { it.contains("appops") })
    }

    @Test
    fun `connect falha — tudo pulado`() {
        val fake = wolfFake(connectErr = "AdbAuthException: authorization rejected")
        val reports = runWolf(fake)
        assertEquals(1, reports.size)
        assertFalse(reports[0].success)
        assertTrue(reports[0].detail.contains("auth", ignoreCase = true))
    }

    @Test
    fun `package genérico — grant das permissões, SEM ritual nem validação wolf`() {
        val fake = FakeAdbSession(
            shellOutputs = mapOf(
                "dumpsys package com.example.other" to "required permissions:\n  U 0: android.permission.CAMERA\n",
            ),
        )
        val reports = InstallerFlow(fake).run("10.0.0.9", 5555, "/sdcard/other.apk") { "com.example.other" }
        assertTrue(reports.none { it.name.startsWith("ritual") })
        assertTrue(reports.none { it.name.startsWith("validação") })
        assertTrue(fake.shellCommands.contains("pm grant com.example.other android.permission.CAMERA"))
        assertTrue(reports.all { it.success })
    }

    @Test
    fun `package não detectado — pulado com motivo`() {
        val fake = FakeAdbSession()
        val reports = InstallerFlow(fake).run("10.0.0.9", 5555, "/sdcard/x.apk") { null }
        val pkg = reports.first { it.name == "package" }
        assertFalse(pkg.success)
        assertTrue(reports.all { it.name in listOf("connect", "install", "package") || it.skipped })
    }
}