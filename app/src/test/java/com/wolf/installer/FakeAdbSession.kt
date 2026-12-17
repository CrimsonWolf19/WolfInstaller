package com.wolf.installer

/** Fake de AdbSession para testes unitários (grava comandos, devolve saídas pré-programadas). */
class FakeAdbSession(
    private val connectError: String? = null,
    private val shellOutputs: Map<String, String> = emptyMap(),
    private val shellErrors: Map<String, String> = emptyMap(),
    private val installResult: InstallOutcome = InstallOutcome(success = true),
) : AdbSession {

    var connected = false
    var lastTarget: String? = null
    val shellCommands = mutableListOf<String>()
    var lastInstalledApk: String? = null

    override fun connect(host: String, port: Int): AdbResult {
        if (connectError != null) return AdbResult(false, "", connectError)
        connected = true
        lastTarget = "$host:$port"
        return AdbResult(true, "connected to $host:$port")
    }

    override fun install(apkPath: String): InstallOutcome {
        lastInstalledApk = apkPath
        return installResult
    }

    override fun shell(command: String): AdbResult {
        shellCommands += command
        val err = shellErrors[command]
        if (err != null) return AdbResult(false, shellOutputs[command] ?: "", err)
        val out = shellOutputs[command] ?: ""
        return AdbResult(true, out)
    }

    override fun close() {
        connected = false
    }
}