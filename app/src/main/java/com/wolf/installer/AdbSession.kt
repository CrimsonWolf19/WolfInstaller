package com.wolf.installer

/** Resultado genérico de um comando/ação ADB (output bruto preservado). */
data class AdbResult(val success: Boolean, val output: String = "", val error: String = "")

/** Resultado de install (motivo bruto do Android preservado). */
data class InstallOutcome(val success: Boolean, val reason: String = "")

/** Contrato da camada ADB — testável com fake; produção usa DadbAdbSession. */
interface AdbSession {
    fun connect(host: String, port: Int): AdbResult
    fun install(apkPath: String): InstallOutcome
    fun shell(command: String): AdbResult
    fun close()
}