package com.mrtt.client.ui.deploy

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertFalse
import org.junit.Test

class SshKeyTextTest {
    private fun generated(type: Int, bits: Int, openssh: Boolean, passphrase: String?): String {
        val pair = KeyPair.genKeyPair(JSch(), type, bits)
        val out = ByteArrayOutputStream()
        if (openssh) pair.writeOpenSSHv1PrivateKey(out, passphrase?.toByteArray()) else pair.writePrivateKey(out, passphrase?.toByteArray())
        return out.toString(Charsets.UTF_8.name())
    }

    private fun assertLoads(key: String, passphrase: String?) {
        val pair = KeyPair.load(JSch(), normalizePrivateKey(key).toByteArray(), null)
        if (passphrase != null) pair.decrypt(passphrase)
        assertFalse(pair.isEncrypted)
    }

    @Test
    fun everyKeyTypeLoadsAsPastedWithCrlfOrOnOneLine() {
        val keys = listOf(
            Triple(KeyPair.RSA, 3072, false), Triple(KeyPair.RSA, 3072, true),
            Triple(KeyPair.ECDSA, 256, false), Triple(KeyPair.ECDSA, 384, true),
            Triple(KeyPair.ED25519, 256, true), Triple(KeyPair.ED448, 456, true),
        )
        for ((type, bits, openssh) in keys) for (pass in listOf(null, "secret")) {
            val key = generated(type, bits, openssh, pass)
            assertLoads(key, pass)
            assertLoads("  " + key.replace("\n", "\r\n") + "\r\n", pass)
            if (pass == null) assertLoads(key.trim().replace("\n", " "), pass)
        }
    }
}
