package com.wolf.installer

import android.app.Activity
import android.util.Log
import android.content.Intent
import android.os.Bundle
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

        keyPairStore = AdbKeyPairStore(getDir("adb", MODE_PRIVATE))
        mdnsDiscovery = MdnsDiscovery(this)

        etIp.setText(getPreferences(MODE_PRIVATE).getString("last_ip", ""))
        etPort.setText(InstallerDefaults.DEFAULT_PORT.toString())

        findViewById<Button>(R.id.btn_mode_classic).setOnClickListener { setMode(false) }
        findViewById<Button>(R.id.btn_mode_wireless).setOnClickListener { setMode(true) }
        btnPair.setOnClickListener { pair() }
        btnPick.setOnClickListener { pickApk() }
        btnInstall.setOnClickListener { install() }
        btnDiscover.setOnClickListener { discover() }

        setMode(false)
    }

    private fun setMode(isWireless: Boolean) {
        wireless = isWireless
        wirelessFields.visibility = if (isWireless) View.VISIBLE else View.GONE
        tvMode.text = if (isWireless)
            "Modo: Sem fio — pareie (porta + código) e conecte na porta do diálogo"
        else
            "Modo: Clássico — porta ADB TCP (5555)"
        if (!isWireless) etPort.setText(InstallerDefaults.DEFAULT_PORT.toString())
        else etPort.setText("")
    }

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
            val file = File(cacheDir, "selected.apk")
            val input = contentResolver.openInputStream(data.data!!)
                ?: throw IllegalStateException("não foi possível abrir o conteúdo selecionado")
            input.use { stream ->
                file.outputStream().use { output -> stream.copyTo(output) }
            }
            apkPath = file.absolutePath
            tvFile.text = file.name
            log("APK selecionado: ${file.name}")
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
        val port = etPort.text.toString().toIntOrNull() ?: InstallerDefaults.DEFAULT_PORT
        val path = apkPath
        if (ip.isEmpty()) { log("❌ Informe o IP do device."); return }
        if (path == null) { log("❌ Escolha um APK primeiro."); return }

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
