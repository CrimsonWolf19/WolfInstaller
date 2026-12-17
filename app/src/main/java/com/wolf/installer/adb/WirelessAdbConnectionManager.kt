package com.wolf.installer.adb

import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.security.PrivateKey
import java.security.cert.Certificate

/**
 * Implementação concreta do [AbsAdbConnectionManager] (libadb-android) usando a identidade
 * RSA persistente do [AdbKeyPairStore]: a chave privada (PKCS8) + o cert RSA self-signed
 * (Bouncycastle) que ela gera. Evita as APIs hidden `android.sun.*` do exemplo oficial.
 *
 * A libadb faz o pareamento (Spake2) e o connect TLS usando este par chave/cert — a
 * autenticação ADB real vem do cert RSA (e do pareamento prévio).
 */
class WirelessAdbConnectionManager(private val keyPairStore: AdbKeyPairStore) : AbsAdbConnectionManager() {

    init {
        setApi(Build.VERSION.SDK_INT)
    }

    override fun getPrivateKey(): PrivateKey = keyPairStore.getOrCreateKeyPair().private

    override fun getCertificate(): Certificate = keyPairStore.getOrCreateCertificate()

    override fun getDeviceName(): String = AdbKeyPairStore.DEFAULT_KEY_COMMENT
}
