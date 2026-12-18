package com.wolf.installer.adb

import android.content.Context
import android.util.Log
import io.github.muntashirakon.adb.android.AdbMdns

/**
 * Descoberta automática de daemons ADB via mDNS (NSD).
 * Usa o AdbMdns da libadb: anuncia/descobre serviços `_adb-tls-connect._tcp`
 * (porta de connect, estável) e `_adb-tls-pairing._tcp`.
 *
 * Callback: quando um daemon é descoberto, chama onFound(host, port).
 * Stop: cancela a descoberta.
 */
class MdnsDiscovery(private val context: Context) {

    private var mdns: AdbMdns? = null

    /** Inicia a descoberta de `serviceType` ("adb-tls-connect" ou "adb-tls-pairing"). */
    fun discover(serviceType: String, onFound: (host: String, port: Int) -> Unit) {
        stop()
        val listener = AdbMdns.OnAdbDaemonDiscoveredListener { host, port ->
            if (host != null) {
                Log.d("WolfInstaller", "mdns: descoberto $serviceType → ${host.hostAddress}:$port")
                onFound(host.hostAddress!!, port)
            }
        }
        val instance = AdbMdns(context, serviceType, listener)
        mdns = instance
        instance.start()
        Log.d("WolfInstaller", "mdns: descoberta iniciada ($serviceType)")
    }

    /** Cancela a descoberta em curso. */
    fun stop() {
        mdns?.stop()
        mdns = null
        Log.d("WolfInstaller", "mdns: descoberta parada")
    }

    fun isRunning(): Boolean = mdns?.isRunning() ?: false
}