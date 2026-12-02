package com.wdtt.client

import android.content.Context
import org.json.JSONObject
import java.net.URI

internal class TurnBindingConfig private constructor(
    val provider: String,
    val peer: String,
    val endpoint: String,
    val grant: String,
    val workers: Int,
) {
    val label: String get() = if (provider == "max") "Серверная привязка MAX" else "Серверная привязка VK"

    companion object {
        fun parse(text: String): TurnBindingConfig {
            require(text.length <= 4096)
            val json = JSONObject(text)
            val provider = json.getString("provider")
            val peer = json.getString("peer")
            val endpoint = json.getString("url")
            val grant = json.getString("grant")
            val workers = json.optInt("workers", 20)
            val url = URI(endpoint)
            val target = URI("udp://$peer")
            require(
                provider in listOf("vk", "max") && workers in 1..100 &&
                    target.host != null && target.port in 1..65535 && target.rawUserInfo == null &&
                    target.rawPath.isNullOrEmpty() && target.rawQuery == null && target.rawFragment == null &&
                    url.scheme == "https" && url.host != null && url.rawUserInfo == null &&
                    url.rawPath == "/api/turn-binding" && url.rawQuery == null && url.rawFragment == null &&
                    grant.matches(Regex("[A-Za-z0-9_-]{43}"))
            )
            return TurnBindingConfig(provider, peer, endpoint, grant, workers)
        }
    }
}

internal class TurnBindings(context: Context) {
    private val values = context.applicationContext.getSharedPreferences("server_turn_bindings", Context.MODE_PRIVATE)
    private val secrets = SecureStringStore(context)

    fun forPeer(peer: String): TurnBindingConfig? {
        val encrypted = values.getString(peer, null) ?: return null
        val plain = checkNotNull(secrets.decrypt(encrypted)) { "Ключ привязки недоступен. Импортируйте его снова." }
        return TurnBindingConfig.parse(plain)
    }

    fun save(text: String, expectedProvider: String): TurnBindingConfig {
        val config = TurnBindingConfig.parse(text)
        require(config.provider == expectedProvider)
        check(values.edit().putString(config.peer, secrets.encrypt(text)).commit())
        return config
    }

    fun remove(peer: String) {
        check(values.edit().remove(peer).commit())
    }

    fun peers(): List<String> = values.all.keys.sorted()
}
