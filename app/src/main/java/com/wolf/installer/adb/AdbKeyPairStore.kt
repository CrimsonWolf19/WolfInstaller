package com.wolf.installer.adb

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Date
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * Identidade RSA persistente do ADB (2048-bit) + contextos TLS 1.3 pro pareamento e
 * o transporte `A_STLS` (connect). Simplificado (sem Tink/Hilt): a chave privada é
 * guardada em PKCS8 num diretório app-privado (`noBackupFilesDir`), aceitável pra
 * ferramenta pessoal nos próprios devices do usuário.
 *
 * Lógica de `encodeAndroidRsaPublicKey` (struct 524 bytes, byte-a-byte com `adb pubkey`)
 * e de geração de cert self-signed é a da referência AOSP-verified (GlassHaven).
 */
class AdbKeyPairStore(private val storageDir: File) {

    private val lock = Any()

    @Volatile private var cachedKeyPair: KeyPair? = null
    @Volatile private var cachedCert: X509Certificate? = null

    fun getOrCreateKeyPair(): KeyPair {
        cachedKeyPair?.let { return it }
        synchronized(lock) {
            cachedKeyPair?.let { return it }
            storageDir.mkdirs()
            val privFile = File(storageDir, "adbkey.pkcs8")
            val pubFile = File(storageDir, "adbkey.spki")

            val loaded = if (privFile.isFile && pubFile.isFile) {
                runCatching {
                    val kf = KeyFactory.getInstance("RSA")
                    val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes()))
                    val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                    KeyPair(pub, priv)
                }.getOrNull()
            } else null

            val kp = loaded ?: run {
                val gen = KeyPairGenerator.getInstance("RSA")
                gen.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4), SecureRandom())
                gen.generateKeyPair().also { fresh ->
                    privFile.writeBytes(fresh.private.encoded)
                    pubFile.writeBytes(fresh.public.encoded)
                }
            }
            cachedKeyPair = kp
            return kp
        }
    }

    fun adbPublicKeyLine(comment: String = DEFAULT_KEY_COMMENT): String {
        val rsaPub = getOrCreateKeyPair().public as RSAPublicKey
        val b64 = Base64.getEncoder().encodeToString(encodeAndroidRsaPublicKey(rsaPub))
        return if (comment.isBlank()) b64 else "$b64 $comment"
    }

    /** Cert RSA self-signed (cacheado), correspondente à chave privada. Usado pelo connect ADB. */
    fun getOrCreateCertificate(): X509Certificate {
        val kp = getOrCreateKeyPair()
        cachedCert?.let { return it }
        return synchronized(lock) {
            cachedCert ?: generateSelfSignedCert(
                kp,
                "SHA256withRSA",
                AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE),
            ).also { cachedCert = it }
        }
    }

    /** Contexto TLS pro connect (A_STLS): apresenta o cert RSA self-signed. */
    fun createConnectSslContext(): SSLContext {
        val kp = getOrCreateKeyPair()
        val cert = getOrCreateCertificate()
        val keyManager = FixedClientKeyManager(kp.private, cert)
        return SSLContext.getInstance("TLSv1.3").apply {
            init(arrayOf<KeyManager>(keyManager), TRUST_ALL_MANAGERS, SecureRandom())
        }
    }

    companion object {
        const val DEFAULT_KEY_COMMENT = "wolf@installer"
        const val ANDROID_RSA_PUBKEY_STRUCT_BYTES = 524
        private const val ALIAS = "adb"
        private const val MODULUS_BYTES = 256
        private const val MODULUS_WORDS = MODULUS_BYTES / 4
        private val R32: BigInteger = BigInteger.ONE.shiftLeft(32)
        private val R2048: BigInteger = BigInteger.ONE.shiftLeft(2048)

        // Listeners _adb-tls-pairing._tcp / _adb-tls-connect._tcp usam certs efêmeros
        // self-signed; a autenticação real vem do SPAKE2+export (pareamento) e do cert RSA (connect).
        internal val TRUST_ALL_MANAGERS: Array<TrustManager> = arrayOf(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )

        /** Contexto TLS efêmero pro handshake de pareamento (cert EC self-signed). */
        fun createEphemeralPairingSslContext(): SSLContext {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val kp = kpg.generateKeyPair()
            val cert = generateSelfSignedCert(
                kp,
                "SHA256withECDSA",
                AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256),
            )
            val km = FixedClientKeyManager(kp.private, cert)
            return SSLContext.getInstance("TLSv1.3").apply {
                init(arrayOf<KeyManager>(km), TRUST_ALL_MANAGERS, SecureRandom())
            }
        }

        fun encodeAndroidRsaPublicKey(pub: RSAPublicKey): ByteArray {
            val n = pub.modulus
            require(n.bitLength() == 2048) { "ADB requires a 2048-bit RSA modulus, got ${n.bitLength()}" }
            val n0inv = R32.subtract(n.mod(R32).modInverse(R32)).mod(R32).toLong()
            val rr = R2048.modPow(BigInteger.valueOf(2L), n)

            val buf = ByteBuffer.allocate(ANDROID_RSA_PUBKEY_STRUCT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(MODULUS_WORDS)
            buf.putInt(n0inv.toInt())
            buf.put(toLittleEndianUnsigned(n, MODULUS_BYTES))
            buf.put(toLittleEndianUnsigned(rr, MODULUS_BYTES))
            buf.putInt(pub.publicExponent.toInt())
            return buf.array()
        }

        private fun toLittleEndianUnsigned(value: BigInteger, len: Int): ByteArray {
            val out = ByteArray(len)
            var cur = value
            for (i in 0 until len) {
                out[i] = cur.toByte()
                cur = cur.shiftRight(8)
            }
            return out
        }

        private fun generateSelfSignedCert(
            keyPair: KeyPair,
            sigAlgName: String,
            sigAlgId: AlgorithmIdentifier,
        ): X509Certificate {
            val now = System.currentTimeMillis()
            val notBefore = Date(now - 24L * 3600_000L)
            val notAfter = Date(now + 3650L * 24L * 3600_000L)
            val dn = X500Name("CN=adb,O=WolfInstaller")

            val tbsGen = V3TBSCertificateGenerator().apply {
                setSerialNumber(ASN1Integer(BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)))
                setSignature(sigAlgId)
                setIssuer(dn)
                setStartDate(Time(notBefore))
                setEndDate(Time(notAfter))
                setSubject(dn)
                setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(keyPair.public.encoded))
            }
            val tbs = tbsGen.generateTBSCertificate()
            val sigBytes = Signature.getInstance(sigAlgName).run {
                initSign(keyPair.private)
                update(tbs.encoded)
                sign()
            }
            val certDer = DERSequence(arrayOf(tbs, sigAlgId, DERBitString(sigBytes))).encoded
            return CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        }
    }

    private class FixedClientKeyManager(
        private val privateKey: PrivateKey,
        private val certificate: X509Certificate,
    ) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: Socket?): String = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, engine: SSLEngine?): String = ALIAS
        override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: Socket?): String = ALIAS
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, engine: SSLEngine?): String = ALIAS
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == ALIAS) arrayOf(certificate) else null
        override fun getPrivateKey(alias: String?): PrivateKey? =
            if (alias == ALIAS) privateKey else null
        override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String> = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String> = arrayOf(ALIAS)
    }
}
