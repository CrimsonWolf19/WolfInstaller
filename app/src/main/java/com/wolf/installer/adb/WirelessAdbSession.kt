package com.wolf.installer.adb

import com.wolf.installer.AdbResult
import com.wolf.installer.AdbSession
import com.wolf.installer.InstallOutcome
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import java.util.concurrent.TimeUnit
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sessão ADB sobre "Depuração sem fio" (wireless debugging) via libadb-android.
 *
 * Fluxo: [pair] (Spake2, código de 6 dígitos, 1ª vez) → [connect] (TLS) → shell/install.
 * O install usa o protocolo SYNC (push do APK pra /data/local/tmp) + `pm install -r`.
 * A identidade RSA/cert vem do [AdbKeyPairStore] (persistente, reaproveitada entre sessões).
 */
class WirelessAdbSession(private val keyPairStore: AdbKeyPairStore) : AdbSession {

    private val manager: AbsAdbConnectionManager = WirelessAdbConnectionManager(keyPairStore)

    init { manager.setTimeout(60, TimeUnit.SECONDS) }

    /** Pareamento (Spake2). Precorra o connect. `pairPort` é a porta do diálogo "Parear com código". */
    fun pair(host: String, pairPort: Int, pairingCode: String): AdbResult {
        Log.d(TAG, "pair: $host:$pairPort (code ${pairingCode.length} dígitos)")
        return try {
            val ok = manager.pair(host, pairPort, pairingCode)
            Log.d(TAG, "pair result: ok=$ok isConnected=${manager.isConnected}")
            if (ok) AdbResult(success = true, output = "Pareado com $host:$pairPort")
            else AdbResult(success = false, error = "Pareamento recusado em $host:$pairPort")
        } catch (e: Exception) {
            Log.e(TAG, "pair exception", e)
            AdbResult(success = false, error = "Pareamento falhou: ${e.message ?: e::class.java.simpleName}")
        }
    }

    override fun connect(host: String, port: Int): AdbResult {
        Log.d(TAG, "connect: $host:$port")
        return try {
            val ok = manager.connect(host, port)
            Log.d(TAG, "connect result: ok=$ok isConnected=${manager.isConnected}")
            if (ok || manager.isConnected) AdbResult(success = true, output = "Conectado (TLS) a $host:$port")
            else AdbResult(success = false, error = "Connect falhou em $host:$port (já conectado? porta errada?)")
        } catch (e: Exception) {
            Log.e(TAG, "connect exception", e)
            AdbResult(success = false, error = "Connect falhou: ${e.message ?: e::class.java.simpleName}")
        }
    }

    override fun shell(command: String): AdbResult {
        Log.d(TAG, "shell: $command")
        return try {
            val stream = manager.openStream("shell:$command")
            Log.d(TAG, "shell stream opened, lendo output…")
            // Lê até EOF. Se o stream fechar ("Stream closed"), captura o que vier antes.
            val text = readAllTolerant(stream.openInputStream())
            Log.d(TAG, "shell done: ${text.length} chars, contemSuccess=${text.contains("Success")}")
            AdbResult(success = true, output = text)
        } catch (e: Exception) {
            Log.e(TAG, "shell exception '$command'", e)
            AdbResult(success = false, error = "shell '$command' falhou: ${e.message ?: e::class.java.simpleName}")
        }
    }

    override fun install(apkPath: String): InstallOutcome {
        Log.d(TAG, "install: $apkPath")
        return try {
            val file = File(apkPath)
            if (!file.isFile) return InstallOutcome(success = false, reason = "APK não encontrado: $apkPath")
            val remotePath = "/data/local/tmp/wolf_installer_${file.name}"
            Log.d(TAG, "install: push ${file.length()} bytes -> $remotePath")
            pushFile(file, remotePath)
            Log.d(TAG, "install: push OK, rodando pm install -r $remotePath")
            // Retry: o shell pode ter output parcial se o stream fechar antes de "Success".
            var lastOut = ""
            var ok = false
            repeat(3) { attempt ->
                val res = shell("pm install -r $remotePath")
                lastOut = res.output
                ok = res.success && lastOut.contains("Success")
                Log.d(TAG, "install attempt ${attempt + 1}: success=${res.success} output='${trim(lastOut)}'")
                if (ok) return@repeat
            }
            runCatching { shell("rm $remotePath") }
            val reason = if (ok) "Instalado em $remotePath" else "pm install: ${trim(lastOut.ifBlank { "sem output (stream fechado?)" })}"
            Log.d(TAG, "install final: ok=$ok reason=$reason")
            InstallOutcome(success = ok, reason = reason)
        } catch (e: Exception) {
            Log.e(TAG, "install exception", e)
            InstallOutcome(success = false, reason = "install falhou: ${e.message ?: e::class.java.simpleName}")
        }
    }

    override fun close() {
        runCatching { manager.disconnect() }
    }

    // ---- push via protocolo SYNC ----

    private fun pushFile(file: File, remotePath: String) {
        val stream = manager.openStream("sync:")
        val output: OutputStream = stream.openOutputStream()
        val response: InputStream = stream.openInputStream()
        try {
            writeSyncRequest(output, "SEND", "$remotePath,0644")
            val buffer = ByteArray(64 * 1024)
            file.inputStream().use { src ->
                var count: Int
                while (src.read(buffer).also { count = it } != -1) {
                    if (count == 0) continue
                    writeSyncData(output, buffer, count)
                }
            }
            writeSyncIdAndInt(output, "DONE", (System.currentTimeMillis() / 1000L).toInt())
            if (!readSyncStatus(response)) throw IllegalStateException("SYNC push recusado pelo device")
        } finally {
            runCatching { stream.close() }
        }
    }

    private fun writeSyncRequest(output: OutputStream, id: String, payload: String) {
        val bytes = payload.toByteArray(Charsets.US_ASCII)
        output.write(id.toByteArray(Charsets.US_ASCII))
        output.write(intLE(bytes.size))
        output.write(bytes)
        output.flush()
    }

    private fun writeSyncData(output: OutputStream, data: ByteArray, count: Int) {
        output.write("DATA".toByteArray(Charsets.US_ASCII))
        output.write(intLE(count))
        output.write(data, 0, count)
        output.flush()
    }

    // Protocolo SYNC: id (4 bytes) + value (4 bytes), SEM campo de length (igual libadb).
    private fun writeSyncIdAndInt(output: OutputStream, id: String, value: Int) {
        output.write(id.toByteArray(Charsets.US_ASCII))
        output.write(intLE(value))
        output.flush()
    }

    // Resposta SYNC: id de 4 bytes ("OKAY"/"FAIL") + length (4) + payload. NÃO ler 8 bytes pro id.
    private fun readSyncStatus(response: InputStream): Boolean {
        val id = String(readExact(response, 4), Charsets.US_ASCII)
        if (id == "OKAY") return true
        if (id == "FAIL") {
            val len = ByteBuffer.wrap(readExact(response, 4)).order(ByteOrder.LITTLE_ENDIAN).int
            if (len > 0) readExact(response, len) // consome mensagem de erro
            return false
        }
        throw IllegalStateException("Resposta SYNC inesperada: $id")
    }

    private fun intLE(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun readExact(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val c = input.read(buf, read, n - read)
            if (c == -1) break
            read += c
        }
        return buf
    }

    // Lê até EOF; trata "Stream closed" como fim (output parcial válido), não como falha.
    private fun readAllTolerant(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        try {
            var c: Int
            while (input.read(buffer).also { c = it } != -1) {
                out.write(buffer, 0, c)
            }
        } catch (e: Exception) {
            // Stream fechado (CLSE/peer) — captura o que já foi lido.
            Log.d(TAG, "readAllTolerant: stream fechado durante leitura (${e.message}); capturados ${out.size()} bytes")
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun trim(s: String): String = s.trim()

    companion object {
        private const val TAG = "WolfInstaller"
    }
}
