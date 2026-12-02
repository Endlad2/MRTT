package com.wdtt.client

import android.content.Context
import org.json.JSONObject
import org.json.JSONArray
import java.net.URI
import java.util.Base64
import kotlinx.coroutines.flow.first

internal class TurnBindingConfig private constructor(
    val provider: String,
    val peer: String,
    val endpoint: String,
    val grant: String,
    val workers: Int,
    val pin: String,
) {
    fun workerCount(requested: Int): Int = requested.coerceIn(1, workers)
    val label: String get() = if (provider == "max") "Серверная привязка MAX" else "Серверная привязка VK"

    fun applyTo(environment: MutableMap<String, String>) {
        environment["MRTT_BINDING_PROVIDER"] = provider
        environment["MRTT_BINDING_URL"] = endpoint
        environment["MRTT_BINDING_GRANT"] = grant
        if (pin.isNotEmpty()) environment["MRTT_BINDING_PIN"] = pin
    }

    fun encode(): String = JSONObject().put("provider", provider).put("peer", peer).put("url", endpoint)
        .put("grant", grant).put("workers", workers).put("pin", pin).toString()

    companion object {
        fun parse(text: String): TurnBindingConfig {
            require(text.length <= 4096)
            val json = JSONObject(text)
            val provider = json.getString("provider")
            val peer = json.getString("peer")
            val endpoint = json.getString("url")
            val grant = json.getString("grant")
            val workers = json.optInt("workers", 20)
            val pin = json.optString("pin")
            val url = URI(endpoint)
            val target = URI("udp://$peer")
            require(
                provider in listOf("vk", "max") && workers in 1..100 &&
                    target.host != null && target.port in 1..65535 && target.rawUserInfo == null &&
                    target.rawPath.isNullOrEmpty() && target.rawQuery == null && target.rawFragment == null &&
                    url.scheme == "https" && url.host != null && url.rawUserInfo == null &&
                    url.rawPath == "/api/turn-binding" && url.rawQuery == null && url.rawFragment == null &&
                    grant.matches(Regex("[A-Za-z0-9_-]{43}")) &&
                    (pin.isEmpty() || pin.startsWith("sha256/") && Base64.getDecoder().decode(pin.removePrefix("sha256/")).size == 32)
            )
            return TurnBindingConfig(provider, peer, endpoint, grant, workers, pin)
        }
    }
}

internal data class ProfileTurnBindings(
    val selected: String,
    val grants: List<TurnBindingConfig>,
    val defaultTunnel: Boolean = false,
    val serverSelected: Boolean = true,
) {
    init {
        require(grants.size in 1..2 && grants.map { it.provider }.distinct().size == grants.size)
        require(grants.any { it.provider == selected } && grants.map { it.peer }.distinct().size == 1)
    }

    val active: TurnBindingConfig get() = grants.first { it.provider == selected }

    fun encode(): String = JSONObject().put("selected", selected)
        .put("bindings", JSONArray(grants.map { JSONObject(it.encode()) })).put("default_tunnel", defaultTunnel)
        .put("server_selected", serverSelected).toString()

    companion object {
        fun parse(text: String): ProfileTurnBindings {
            require(text.length <= 8192)
            val json = JSONObject(text)
            val entries = json.optJSONArray("bindings")
            if (entries == null) {
                val single = TurnBindingConfig.parse(text)
                return ProfileTurnBindings(single.provider, listOf(single))
            }
            require(entries.length() in 1..2)
            return ProfileTurnBindings(json.getString("selected"), List(entries.length()) {
                TurnBindingConfig.parse(entries.getJSONObject(it).toString())
            }, json.optBoolean("default_tunnel"), json.optBoolean("server_selected", true))
        }
    }
}

internal class TurnBindings(context: Context) {
    private val values = context.applicationContext.getSharedPreferences("server_turn_bindings", Context.MODE_PRIVATE)
    private val secrets = SecureStringStore(context)
    private val profiles = ProfilesStore(context)
    private val settings = SettingsStore(context)

    suspend fun forProfile(profileId: String, peer: String): TurnBindingConfig? {
        val saved = storedOptions(profileId, peer)
        val provider = settings.transportProvider(profileId).first() ?: saved?.selected ?: "vk"
        if (saved?.serverSelected == true) {
            return checkNotNull(saved.grants.firstOrNull { it.provider == provider }) {
                "В этом профиле нет серверного доступа ${provider.uppercase()}."
            }.also { requirePeer(it, peer) }
        }
        return if (provider == "max") checkNotNull(ownMax(profileId, peer)) { "Привяжите свой аккаунт MAX." } else null
    }

    fun ownMax(profileId: String, peer: String): TurnBindingConfig? = values.getString("own-max:$profileId", null)?.let {
        TurnBindingConfig.parse(checkNotNull(secrets.decrypt(it))).takeIf { config -> config.peer == peer }
    }

    fun saveOwnMax(profileId: String, peer: String, text: String) {
        val config = TurnBindingConfig.parse(text)
        require(profileId.isNotBlank() && config.provider == "max" && config.peer == peer)
        check(values.edit().putString("own-max:$profileId", secrets.encrypt(config.encode())).commit())
    }

    suspend fun options(profileId: String, peer: String): ProfileTurnBindings? =
        storedOptions(profileId, peer)?.also { requirePeer(it.active, peer) }

    private fun requirePeer(config: TurnBindingConfig, peer: String) {
        check(config.peer == peer) { "У привязки другой адрес или порт подключения." }
    }

    suspend fun storedOptions(profileId: String, peer: String): ProfileTurnBindings? {
        if (profileId.isBlank()) return null
        val encrypted = profiles.encryptedBinding(profileId) ?: values.getString("profile:$profileId", null)
        if (encrypted == null) {
            check(!values.contains(peer)) { "Переимпортируйте прежнюю серверную привязку в этот профиль." }
            return null
        }
        val plain = checkNotNull(secrets.decrypt(encrypted)) { "Ключ привязки недоступен. Импортируйте его снова." }
        return ProfileTurnBindings.parse(plain)
    }

    suspend fun save(profileId: String, peer: String, text: String, expectedProvider: String): TurnBindingConfig {
        val config = TurnBindingConfig.parse(text)
        require(profileId.isNotBlank() && config.provider == expectedProvider && config.peer == peer)
        val previous = runCatching { options(profileId, peer) }.getOrNull()
        val grants = previous?.grants.orEmpty().filterNot { it.provider == config.provider } + config
        profiles.updateBinding(profileId, secrets.encrypt(ProfileTurnBindings(config.provider, grants, previous?.defaultTunnel == true).encode()))
        values.edit().remove("profile:$profileId").remove(peer).apply()
        return config
    }

    suspend fun select(profileId: String, peer: String, provider: String): Boolean {
        val options = options(profileId, peer) ?: return false
        if (options.grants.none { it.provider == provider }) return false
        profiles.updateBinding(profileId, secrets.encrypt(options.copy(selected = provider, serverSelected = true).encode()))
        return true
    }

    suspend fun selectSource(profileId: String, peer: String, useServer: Boolean): Boolean {
        val saved = storedOptions(profileId, peer) ?: return !useServer
        if (useServer) requirePeer(saved.active, peer)
        profiles.updateBinding(profileId, secrets.encrypt(saved.copy(serverSelected = useServer).encode()))
        return true
    }

    suspend fun remove(profileId: String, peer: String) {
        check(values.edit().remove("profile:$profileId").remove(peer).commit())
        profiles.updateBinding(profileId, null)
    }

    suspend fun hasBinding(profileId: String, peer: String): Boolean =
        profiles.encryptedBinding(profileId) != null || values.contains("profile:$profileId") || values.contains(peer)
}
