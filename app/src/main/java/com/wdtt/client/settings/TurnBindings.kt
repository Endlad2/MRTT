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

    fun applyTo(environment: MutableMap<String, String>) {
        environment["MRTT_BINDING_PROVIDER"] = provider
        environment["MRTT_BINDING_URL"] = endpoint
        environment["MRTT_BINDING_GRANT"] = grant
    }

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

    fun forProfile(profileId: String, peer: String): TurnBindingConfig? {
        if (profileId.isBlank()) return null
        val encrypted = values.getString("profile:$profileId", null)
        if (encrypted == null) {
            check(!values.contains(peer)) { "Переимпортируйте прежнюю серверную привязку в этот профиль." }
            return null
        }
        val plain = checkNotNull(secrets.decrypt(encrypted)) { "Ключ привязки недоступен. Импортируйте его снова." }
        return TurnBindingConfig.parse(plain).also {
            check(it.peer == peer) { "Адрес профиля изменился. Импортируйте привязку заново." }
        }
    }

    fun save(profileId: String, peer: String, text: String, expectedProvider: String): TurnBindingConfig {
        val config = TurnBindingConfig.parse(text)
        require(profileId.isNotBlank() && config.provider == expectedProvider && config.peer == peer)
        check(values.edit().putString("profile:$profileId", secrets.encrypt(text)).remove(peer).commit())
        return config
    }

    fun remove(profileId: String, peer: String) {
        check(values.edit().remove("profile:$profileId").remove(peer).commit())
    }

    fun hasBinding(profileId: String, peer: String): Boolean =
        values.contains("profile:$profileId") || values.contains(peer)
}
