package com.wolf.installer.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class AdbSpake2Test {

    /**
     * SPAKE2: client e server com a MESMA senha derivam o MESMO segredo compartilhado
     * (64 bytes). Propriedade fundamental do adb pair — validado localmente, sem rede.
     */
    @Test
    fun spake2ClientServerDerivamMesmoSegredo() {
        val password = "283801".toByteArray(Charsets.US_ASCII) // código de pareamento de exemplo

        val client = AdbSpake2(AdbSpake2.Role.CLIENT)
        val server = AdbSpake2(AdbSpake2.Role.SERVER)

        val clientMsg = client.generateMessage(password)
        val serverMsg = server.generateMessage(password)

        assertEquals(AdbSpake2.MSG_SIZE, clientMsg.size)
        assertEquals(AdbSpake2.MSG_SIZE, serverMsg.size)

        val clientKey = client.processMessage(serverMsg)
        val serverKey = server.processMessage(clientMsg)

        assertEquals(AdbSpake2.EXPORTED_KEY_SIZE, clientKey.size)
        assertArrayEquals("client e server devem derivar o mesmo segredo", clientKey, serverKey)
    }

    /** Senhas diferentes → segredos diferentes (não-colisão). */
    @Test
    fun spake2SenhasDiferivasNaoColidem() {
        val client = AdbSpake2(AdbSpake2.Role.CLIENT)
        val server = AdbSpake2(AdbSpake2.Role.SERVER)
        val clientMsg = client.generateMessage("111111".toByteArray())
        val serverMsg = server.generateMessage("222222".toByteArray())
        val keyA = client.processMessage(serverMsg)
        val keyB = server.processMessage(clientMsg)
        org.junit.Assert.assertFalse("senhas diferentes devem gerar segredos diferentes", keyA.contentEquals(keyB))
    }

    /** AdbPairingCipher: encrypt → decrypt round-trip com chave de 64 bytes (segredo Spake2). */
    @Test
    fun pairingCipherRoundTrip() {
        val sharedKey = ByteArray(64) { (it.toByte()) } // chave fictícia de 64 bytes
        val cipher = AdbPairingCipher(sharedKey)
        val plaintext = "peer-info-payload".toByteArray(Charsets.UTF_8)
        val ciphertext = cipher.encrypt(plaintext)
        val decrypted = cipher.decrypt(ciphertext)
        assertArrayEquals(plaintext, decrypted)
    }

    /** AdbPairingFraming: writePacket → readPacket round-trip. */
    @Test
    fun framingPacketRoundTrip() {
        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        val payload = "hello-pairing".toByteArray(Charsets.US_ASCII)
        AdbPairingFraming.writePacket(out, AdbPairingFraming.PACKET_TYPE_SPAKE2_MSG, payload)

        val input = DataInputStream(ByteArrayInputStream(baos.toByteArray()))
        val read = AdbPairingFraming.readPacket(input, AdbPairingFraming.PACKET_TYPE_SPAKE2_MSG)
        assertArrayEquals(payload, read)
    }

    /** AdbPairingFraming: encodePeerInfo → decodePeerInfo round-trip. */
    @Test
    fun peerInfoRoundTrip() {
        val guid = "adb-29241HFGN31SCU-4Q85c4"
        val encoded = AdbPairingFraming.encodePeerInfo(AdbPairingFraming.PEER_TYPE_DEVICE_GUID, guid)
        assertEquals(AdbPairingFraming.PEER_INFO_SIZE, encoded.size)
        val (type, decoded) = AdbPairingFraming.decodePeerInfo(encoded)
        assertEquals(AdbPairingFraming.PEER_TYPE_DEVICE_GUID, type)
        assertEquals(guid, decoded)
    }
}
