package com.wolf.installer

import android.app.Activity
import android.util.Log
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wolf.installer.adb.AdbKeyPairStore
import com.wolf.installer.adb.MdnsDiscovery
import com.wolf.installer.adb.WirelessAdbSession
import java.io.File

/**
 * Tela única: modo (Clássico / Sem fio), IP + porta, pareamento (wireless), escolha do APK,
 * botão Instalar, log append-only. No modo "Sem fio" aparece os campos de pareamento
 * (porta + código) e o botão "Parear" antes de instalar.
 */
class MainActivity : Activity() {

    private lateinit var etIp: EditText
    private lateinit var etPort: EditText
    private lateinit var etPairPort: EditText
    private lateinit var etCode: EditText
    private lateinit var tvMode: TextView
    private lateinit var wirelessFields: LinearLayout
    private lateinit var tvFile: TextView
    private lateinit var tvLog: TextView
    private lateinit var scrollLog: ScrollView
    private lateinit var btnPick: Button
    private lateinit var btnInstall: Button
    private lateinit var btnPair: Button
    private lateinit var btnDiscover: Button
    private lateinit var btnTryConnect: Button

    private var apkPath: String? = null
    private var wireless = false
    private lateinit var keyPairStore: AdbKeyPairStore
    private lateinit var mdnsDiscovery: MdnsDiscovery

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etIp = findViewById(R.id.et_ip)
        etPort = findViewById(R.id.et_port)
        etPairPort = findViewById(R.id.et_pair_port)
        etCode = findViewById(R.id.et_code)
        tvMode = findViewById(R.id.tv_mode)
        wirelessFields = findViewById(R.id.wireless_fields)
        tvFile = findViewById(R.id.tv_file)
        tvLog = findViewById(R.id.tv_log)
        scrollLog = findViewById(R.id.scroll_log)
        btnPick = findViewById(R.id.btn_pick)
        btnInstall = findViewById(R.id.btn_install)
        btnPair = findViewById(R.id.btn_pair)
        btnDiscover = findViewById(R.id.btn_discover)
        btnTryConnect = findViewById(R.id.btn_try_connect)

        keyPairStore = AdbKeyPairStore(getDir("adb", MODE_PRIVATE))
        mdnsDiscovery = MdnsDiscovery(this)

        etIp.setText(getPreferences(MODE_PRIVATE).getString("last_ip", ""))

        findViewById<Button>(R.id.btn_mode_classic).setOnClickListener { setMode(false) }
        findViewById<Button>(R.id.btn_mode_wireless).setOnClickListener { setMode(true) }
        btnPair.setOnClickListener { pair() }
        btnPick.setOnClickListener { pickApk() }
        btnInstall.setOnClickListener { install() }
        btnDiscover.setOnClickListener { discover() }
        btnTryConnect.setOnClickListener { tryConnect() }

        // Restaura o APK selecionado (cópia em filesDir sobrevive à limpeza de cache).
        val savedApk = getPreferences(MODE_PRIVATE).getString("last_apk", null)
        if (savedApk != null && File(savedApk).exists()) {
            apkPath = savedApk
            tvFile.text = File(savedApk).name
        }
        // v1.3: persiste TUDO — também porta de pareamento + código (avisando que podem estar velhos).
        val savedPairPort = getPreferences(MODE_PRIVATE).getString("last_pair_port", "")
        etPairPort.setText(savedPairPort)
        etCode.setText(getPreferences(MODE_PRIVATE).getString("last_code", ""))
        if (!savedPairPort.isNullOrEmpty()) {
            log("⚠️ pareamento lembrado (porta $savedPairPort + código) — a porta/código mudam a cada sessão: pode estar defasado.")
        }
        // setMode restaura o modo salvo + a porta PRÓPRIA de cada modo.
        setMode(getPreferences(MODE_PRIVATE).getString("last_mode", "classic") == "wireless")
        // Watchers ligados DEPOIS da restauração (sem escrita espúria).
        persistOnChange(etPort) { portKey(wireless) }
        persistOnChange(etPairPort) { "last_pair_port" }
        persistOnChange(etCode) { "last_code" }
    }

    /** Liga um TextWatcher que persiste o conteúdo do campo sob a chave dada. */
    private fun persistOnChange(edit: EditText, keyProvider: () -> String) {
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                getPreferences(MODE_PRIVATE).edit()
                    .putString(keyProvider(), s?.toString()?.trim().orEmpty()).apply()
            }
        })
    }

    private fun setMode(isWireless: Boolean) {
        wireless = isWireless
        wirelessFields.visibility = if (isWireless) View.VISIBLE else View.GONE
        tvMode.text = if (isWireless)
            "Modo: Sem fio — pareie (porta + código) e conecte na porta do diálogo"
        else
            "Modo: Clássico — porta ADB TCP (5555)"
        getPreferences(MODE_PRIVATE).edit()
            .putString("last_mode", if (isWireless) "wireless" else "classic").apply()
        // Cada modo guarda a PRÓPRIA porta: Clássico = 5555; Sem fio = a do mDNS/digitada.
        etPort.setText(
            getPreferences(MODE_PRIVATE).getString(
                portKey(isWireless),
                if (isWireless) "" else InstallerDefaults.DEFAULT_PORT.toString()
            )
        )
    }

    /** Chave da porta lembrada, específica de cada modo. */
    private fun portKey(isWireless: Boolean) =
        if (isWireless) "last_port_wireless" else "last_port_classic"

    private fun pickApk() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "application/vnd.android.package-archive"
        }
        startActivityForResult(intent, REQ_PICK)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data?.data == null) return
        try {
            // filesDir (não cacheDir): a cópia sobrevive à limpeza de cache pelo Android.
            val file = File(filesDir, "selected.apk")
            val input = contentResolver.openInputStream(data.data!!)
                ?: throw IllegalStateException("não foi possível abrir o conteúdo selecionado")
            input.use { stream ->
                file.outputStream().use { output -> stream.copyTo(output) }
            }
            apkPath = file.absolutePath
            val displayName = data.data?.lastPathSegment ?: file.name
            tvFile.text = displayName
            getPreferences(MODE_PRIVATE).edit().putString("last_apk", file.absolutePath).apply()
            log("APK selecionado: $displayName")
        } catch (e: Exception) {
            log("❌ Erro ao ler o APK — ${e.message}")
        }
    }

    /** Descoberta automática via mDNS: preenche IP + porta de connect. */
    private fun discover() {
        Log.d("WolfInstaller", "discover(): clicado")
        log("--- descobrindo via mDNS (adb-tls-connect) ---")
        btnDiscover.isEnabled = false
        mdnsDiscovery.discover("adb-tls-connect") { host, port ->
            runOnUiThread {
                etIp.setText(host)
                etPort.setText(port.toString())
                log("✅ Descoberto: $host:$port (porta de connect)")
                log("(porta de pareamento + código ainda são manuais)")
                btnDiscover.isEnabled = true
                mdnsDiscovery.stop()
            }
        }
    }

    /**
     * Tenta conectar usando SÓ IP + porta (sem parear). Pode falhar por autenticação,
     * mas a tentativa é sempre permitida — serve para testar se o device já confia
     * na chave salva de um pareamento anterior.
     */
    private fun tryConnect() {
        val ip = etIp.text.toString().trim()
        val port = etPort.text.toString().trim().toIntOrNull()
        if (ip.isEmpty()) { log("❌ Informe o IP."); return }
        if (port == null) { log("❌ Informe a porta de connect."); return }
        getPreferences(MODE_PRIVATE).edit().putString("last_ip", ip).apply()
        val mode = if (wireless) "sem fio" else "clássico"
        Log.d("WolfInstaller", "tryConnect(): ip=$ip port=$port mode=$mode (SEM pareamento)")
        log("--- tentando conectar $ip:$port ($mode) SEM pareamento ---")
        btnTryConnect.isEnabled = false
        Thread {
            val adb: AdbSession = if (wireless) WirelessAdbSession(keyPairStore) else DadbAdbSession()
            val res = adb.connect(ip, port)
            Log.d("WolfInstaller", "tryConnect(): success=${res.success} output='${res.output}' error='${res.error}'")
            runOnUiThread {
                log((if (res.success) "✅ " else "❌ ") + (res.output.ifEmpty { res.error }))
                if (!res.success) {
                    log("   (falhou sem parear — use 'Parear' ou o mDNS; a porta de connect muda a cada sessão)")
                }
                adb.close()
                btnTryConnect.isEnabled = true
            }
        }.start()
    }

    private fun pair() {
        val ip = etIp.text.toString().trim()
        val pairPort = etPairPort.text.toString().toIntOrNull()
        val code = etCode.text.toString().trim()
        if (ip.isEmpty()) { log("❌ Informe o IP."); return }
        if (pairPort == null) { log("❌ Informe a porta de pareamento."); return }
        if (code.length != 6) { log("❌ Código de pareamento deve ter 6 dígitos."); return }

        getPreferences(MODE_PRIVATE).edit().putString("last_ip", ip).apply()
        btnPair.isEnabled = false
        Log.d("WolfInstaller", "pair(): clicado ip=$ip pairPort=$pairPort codeLen=${code.length}")
        log("--- pareando $ip:$pairPort ---")
        Thread {
            val res = WirelessAdbSession(keyPairStore).pair(ip, pairPort, code)
            Log.d("WolfInstaller", "pair(): thread terminou success=${res.success} error=${res.error}")
            runOnUiThread {
                log((if (res.success) "✅ " else "❌ ") + (res.output.ifEmpty { res.error }))
                btnPair.isEnabled = true
            }
        }.start()
    }

    private fun install() {
        val ip = etIp.text.toString().trim()
        val port = etPort.text.toString().trim().toIntOrNull()
        val path = apkPath
        if (ip.isEmpty()) { log("❌ Informe o IP do device."); return }
        if (port == null) {
            log(if (wireless)
                "❌ Informe a porta de connect (no Sem fio NÃO é 5555 — use a porta do diálogo ou mDNS)."
            else "❌ Porta de connect inválida.")
            return
        }
        if (path == null) { log("❌ Escolha um APK primeiro."); return }
        if (wireless && etPairPort.text.toString().isBlank()) {
            log("(tentando conectar SEM pareamento prévio — pode falhar por autenticação)")
        }

        getPreferences(MODE_PRIVATE).edit().putString("last_ip", ip).apply()
        btnInstall.isEnabled = false
        val mode = if (wireless) "sem fio" else "clássico"
        Log.d("WolfInstaller", "install(): clicado ip=$ip port=$port mode=$mode apk=$path")
        log("--- instalando ${File(path).name} em $ip:$port ($mode) ---")

        Thread {
            val adb: AdbSession = if (wireless) WirelessAdbSession(keyPairStore) else DadbAdbSession()
            Log.d("WolfInstaller", "install(): thread iniciada, mode=$mode")
            val reports = InstallerFlow(adb).run(ip, port, path) { pkgPath ->
                packageManager.getPackageArchiveInfo(pkgPath, 0)?.packageName
            }
            Log.d("WolfInstaller", "install(): flow terminou, ${reports.size} reports")
            runOnUiThread {
                for (r in reports) log(ReportFormatter.format(listOf(r)))
                btnInstall.isEnabled = true
            }
        }.start()
    }

    /** Log append-only: nunca reescreve, só acrescenta. */
    private fun log(line: String) {
        Log.d("WolfInstaller", line)
        tvLog.append(line + "\n")
        scrollLog.post { scrollLog.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    companion object {
        private const val REQ_PICK = 42
    }
}
