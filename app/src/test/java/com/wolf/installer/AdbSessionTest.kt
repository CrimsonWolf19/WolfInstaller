package com.wolf.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbSessionTest {

    @Test
    fun `fake grava comandos shell e devolve output bruto`() {
        val fake = FakeAdbSession(shellOutputs = mapOf("dumpsys package x" to "versionCode=35"))
        fake.connect("192.168.2.103", 5555)
        val out = fake.shell("dumpsys package x")
        assertTrue(fake.connected)
        assertEquals("192.168.2.103:5555", fake.lastTarget)
        assertTrue(out.success)
        assertEquals("versionCode=35", out.output)
        assertEquals(listOf("dumpsys package x"), fake.shellCommands)
    }

    @Test
    fun `shell com saída de erro marca success=false e guarda stderr`() {
        val fake = FakeAdbSession(
            shellOutputs = mapOf("pm grant a b" to ""),
            shellErrors = mapOf("pm grant a b" to "SecurityException"),
        )
        val out = fake.shell("pm grant a b")
        assertFalse(out.success)
        assertEquals("SecurityException", out.error)
    }

    @Test
    fun `install devolve resultado com motivo bruto`() {
        val fake = FakeAdbSession(installResult = InstallOutcome(success = false, reason = "INSTALL_FAILED_VERSION_DOWNGRADE"))
        val res = fake.install("/sdcard/x.apk")
        assertFalse(res.success)
        assertEquals("INSTALL_FAILED_VERSION_DOWNGRADE", res.reason)
        assertEquals("/sdcard/x.apk", fake.lastInstalledApk)
    }

    @Test
    fun `connect falha com auth vira output de erro`() {
        val fake = FakeAdbSession(connectError = "AdbAuthException: authorization rejected")
        val out = fake.connect("10.0.0.5", 5555)
        assertFalse(out.success)
        assertTrue(out.error.contains("auth", ignoreCase = true))
        assertFalse(fake.connected)
    }
}