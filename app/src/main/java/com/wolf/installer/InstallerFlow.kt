package com.wolf.installer

/** Relatório de um passo do fluxo de instalação. */
data class StepReport(val name: String, val success: Boolean, val detail: String = "", val skipped: Boolean = false)

/**
 * Orquestra: connect → install → detecção de package → grant genérico →
 * ritual WolfFloat (só se package == WOLF_PACKAGE) → validação.
 * Não aborta no primeiro erro: cada passo vira StepReport; após falha de
 * install/package, os demais são marcados "pulado".
 */
class InstallerFlow(private val adb: AdbSession) {

    fun run(host: String, port: Int, apkPath: String, pkgResolver: (String) -> String?): List<StepReport> {
        val reports = mutableListOf<StepReport>()

        val conn = adb.connect(host, port)
        reports += StepReport("connect", conn.success, if (conn.success) conn.output else conn.error)
        if (!conn.success) return reports.also { adb.close() }

        val inst = adb.install(apkPath)
        reports += StepReport("install", inst.success, if (inst.success) "installed" else inst.reason)
        if (!inst.success) {
            reports += tail(listOf("package", "grants", "ritual", "validação"))
            adb.close()
            return reports
        }

        val pkg = pkgResolver(apkPath)
        reports += StepReport("package", pkg != null, pkg ?: "package não detectado no APK")
        if (pkg == null) {
            reports += tail(listOf("grants", "ritual", "validação"))
            adb.close()
            return reports
        }

        // Grant genérico: permissões runtime que o próprio APK declara.
        val dp = adb.shell("dumpsys package $pkg")
        val perms = parseRuntimePermissions(dp.output)
        reports += StepReport(
            "grants", dp.success,
            "runtime declaradas: ${perms.joinToString(", ").ifEmpty { "(nenhuma)" }}"
        )
        for (p in perms) {
            val g = adb.shell("pm grant $pkg $p")
            reports += StepReport("grant: $p", g.success, if (g.success) "ok" else g.error)
        }

        if (pkg == InstallerDefaults.WOLF_PACKAGE) {
            ritual(reports, pkg)
            validation(reports, pkg)
        }

        adb.close()
        return reports
    }

    private fun ritual(reports: MutableList<StepReport>, pkg: String) {
        val overlay = adb.shell("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        reports += StepReport("ritual:overlay", overlay.success, if (overlay.success) "ok" else overlay.error)

        val a11y1 = adb.shell("settings put secure enabled_accessibility_services ${InstallerDefaults.ACCESSIBILITY_SERVICE}")
        val a11y2 = adb.shell("settings put secure accessibility_enabled 1")
        reports += StepReport("ritual:acessibilidade", a11y1.success && a11y2.success,
            if (a11y1.success && a11y2.success) "ok" else "${a11y1.error} ${a11y2.error}".trim())

        val logs = adb.shell("pm grant $pkg android.permission.READ_LOGS")
        reports += StepReport("ritual:grant_logs", logs.success, if (logs.success) "ok" else logs.error)

        val launch = adb.shell("am start -n ${InstallerDefaults.MAIN_ACTIVITY}")
        reports += StepReport("ritual:launch", launch.success, if (launch.success) "ok" else launch.error)
    }

    private fun validation(reports: MutableList<StepReport>, pkg: String) {
        val dp = adb.shell("dumpsys package $pkg")
        val code = Regex("versionCode=(\\d+)").find(dp.output)?.groupValues?.get(1)
        reports += StepReport("validação:versionCode", code != null,
            if (code != null) "versionCode=$code" else "não encontrado no dumpsys")

        val ports = adb.shell("grep -iE '${InstallerDefaults.HEX_PORT_8080}|${InstallerDefaults.HEX_PORT_8081}' /proc/net/tcp6")
        val both = ports.output.contains(InstallerDefaults.HEX_PORT_8080) && ports.output.contains(InstallerDefaults.HEX_PORT_8081)
        reports += StepReport("validação:portas", both && ports.success,
            if (both) "8080+8081 bound" else "portas não encontradas: ${ports.output.trim()}")

        val a11y = adb.shell("dumpsys accessibility")
        val bound = a11y.output.contains("HubAccessibilityService")
        reports += StepReport("validação:acessibilidade", bound && a11y.success,
            if (bound) "serviço bound" else "acessibilidade não confirmada")
    }

    private fun tail(names: List<String>) =
        names.map { StepReport(it, success = false, detail = "pulado (não instalado)", skipped = true) }

    companion object {
        /** Extrai permissões runtime declaradas do output de `dumpsys package`. */
        fun parseRuntimePermissions(dumpsysOutput: String): List<String> =
            Regex("U\\s+\\d+:\\s+(android\\.permission\\.[A-Za-z_]+)")
                .findAll(dumpsysOutput).map { it.groupValues[1] }.distinct().toList()
    }
}