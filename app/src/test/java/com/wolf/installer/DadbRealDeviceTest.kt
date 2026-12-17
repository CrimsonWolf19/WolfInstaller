package com.wolf.installer

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Test de VALIDAÇÃO EM CAMPO (Fase 5) — só roda com WOLF_ADB_TARGET definido
 * (ex.: "192.168.2.111:46835"). Fora disso é pulado (não é unit test de lógica).
 * Confirma que a camada Dadb (usada pelo Installer) conecta e roda shell num
 * device real (Chromecast/TV).
 */
class DadbRealDeviceTest {

    @Test
    fun `Dadb conecta e roda shell num device real`() {
        val target = System.getenv("WOLF_ADB_TARGET")
        assumeTrue("sem WOLF_ADB_TARGET — pulado", !target.isNullOrBlank())

        val parts = target!!.split(":")
        val host = parts[0]
        val port = parts[1].toInt()

        val session = DadbAdbSession()
        val conn = session.connect(host, port)
        assertTrue("connect falhou: ${conn.error}", conn.success)

        val out = session.shell("echo wolf-ok")
        session.close()

        assertTrue("shell falhou: ${out.error}", out.success)
        assertTrue("output não contém wolf-ok: ${out.output}", out.output.contains("wolf-ok"))
    }
}