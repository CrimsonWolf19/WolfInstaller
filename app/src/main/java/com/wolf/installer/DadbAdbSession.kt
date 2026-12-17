package com.wolf.installer

import java.io.File
import dadb.Dadb
import dadb.InstallResult

/** Implementação de produção: wrapper fino sobre Dadb. */
class DadbAdbSession : AdbSession {

    private var dadb: Dadb? = null

    override fun connect(host: String, port: Int): AdbResult {
        return try {
            val d = Dadb.create(host, port)
            dadb = d
            AdbResult(true, "connected to $host:$port")
        } catch (e: Exception) {
            AdbResult(false, "", e.message ?: e.javaClass.simpleName)
        }
    }

    override fun install(apkPath: String): InstallOutcome {
        val d = dadb ?: return InstallOutcome(false, "not connected")
        return when (val r = d.install(File(apkPath))) {
            is InstallResult.Success -> InstallOutcome(true)
            is InstallResult.Failure -> InstallOutcome(false, r.reason)
        }
    }

    override fun shell(command: String): AdbResult {
        val d = dadb ?: return AdbResult(false, "", "not connected")
        val r = d.shell(command)
        val err = if (r.exitCode != 0) "exit=${r.exitCode}" else ""
        return AdbResult(r.exitCode == 0, r.output, err)
    }

    override fun close() {
        runCatching { dadb?.close() }
        dadb = null
    }
}