package com.wdtt.client

import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object LegacyMrttLink {
    const val SCHEME = "mrtt://"
    const val SUBSCRIPTION_SCHEME = "mrttsub://"
    private val formatKey = SecretKeySpec(
        MessageDigest.getInstance("SHA-256").digest("mrtt-chiper-key".toByteArray(Charsets.UTF_8)),
        "AES",
    )

    fun importProfile(link: String): ConnectionProfile? {
        val text = link.trim()
        if (!text.startsWith(SCHEME, ignoreCase = true) || text.length > 16_384) return null
        return runCatching {
            val decoded = decrypt(text.drop(SCHEME.length))
            val query = decoded.removePrefix("connect?").replace("&amp;", "&")
            val fields = mutableMapOf<String, String>()
            for (field in query.split('&', ';')) {
                val separator = field.indexOf('=')
                require(separator > 0)
                val key = decode(field.substring(0, separator))
                val value = decode(field.substring(separator + 1))
                require(fields.put(key, value) == null)
            }
            require(fields["v"] == "2")
            val host = fields.getValue("host").removeSurrounding("[", "]")
            val port = fields.getValue("peer").toInt()
            val displayHost = if (':' in host) "[$host]" else host
            val address = URI("udp://$displayHost:$port")
            require(address.host != null && address.port in 1..65535 && address.rawUserInfo == null &&
                address.rawPath.isNullOrEmpty() && address.rawQuery == null && address.rawFragment == null)
            val password = fields["password"].orEmpty()
            require(password.length <= 256 &&
                password.none { it.isISOControl() || it == '|' })
            ConnectionProfile(
                id = UUID.randomUUID().toString(),
                name = fields["name"]?.takeIf { it.isNotBlank() }?.take(100) ?: "MRTT $host",
                peer = "$displayHost:$port",
                vkHashes = "",
                workersPerHash = fields["workers"]?.toIntOrNull()?.coerceIn(1, 100) ?: 9,
                listenPort = fields["client"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 9000,
                password = password,
            )
        }.getOrNull()
    }

    fun importSubscription(link: String): ParsedRemoteSubscription? {
        val text = link.trim()
        if (!text.startsWith(SUBSCRIPTION_SCHEME, ignoreCase = true) || text.length > 512_000) return null
        return runCatching {
            val document = org.json.JSONObject(decrypt(text.drop(SUBSCRIPTION_SCHEME.length)))
            require(document.getInt("v") == 1)
            val entries = document.getJSONArray("links")
            require(entries.length() in 1..1000)
            val profiles = (0 until entries.length()).mapNotNull { index ->
                val item = entries.optJSONObject(index) ?: return@mapNotNull null
                val profile = importProfile(item.optString("link")) ?: return@mapNotNull null
                profile.copy(name = item.optString("name").take(100).ifBlank { profile.name })
            }
            require(profiles.isNotEmpty())
            ParsedRemoteSubscription(profiles = profiles, subscriptionName = document.optString("name").take(100))
        }.getOrNull()
    }

    private fun decrypt(payload: String): String {
        val envelope = runCatching { Base64.getUrlDecoder().decode(payload) }
            .getOrElse { Base64.getDecoder().decode(payload) }
        require(envelope.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, formatKey, GCMParameterSpec(128, envelope, 0, 12))
        return cipher.doFinal(envelope, 12, envelope.size - 12).toString(Charsets.UTF_8)
    }

    private fun decode(value: String): String = URLDecoder.decode(value, Charsets.UTF_8.name())
}
