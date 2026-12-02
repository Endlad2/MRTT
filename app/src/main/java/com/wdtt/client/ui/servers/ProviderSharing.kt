package com.wdtt.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.wdtt.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private const val accountCommand = "/usr/local/bin/wdtt-server --provider-accounts-dir /etc/wdtt/max-accounts --provider-key-file /etc/wdtt/max.key"
private const val bindingPort = 56002

internal suspend fun bindOwnedMaxProfile(context: Context, server: ManagedServer, profile: ConnectionProfile, peer: String, account: String) {
    require(server.adminCertPin.isNotBlank() && profile.password.isNotBlank())
    val host = PeerAddress.host(server.ip).removeSurrounding("[", "]")
    require(PeerAddress.host(peer).removeSurrounding("[", "]").equals(host, true))
    val address = if (':' in host) "[$host]" else host
    withContext(Dispatchers.IO) {
        val keys = ManagedServerSSH.connect(context, server).use { ssh ->
            val payload = JSONObject().put("accounts", JSONArray(listOf(account))).put("peer", peer)
                .put("days", 30).put("password", profile.password).toString().toByteArray()
            try {
                JSONObject(ssh.runRoot("$accountCommand --turn-bindings /etc/wdtt/turn-bindings.json --issue-turn-binding", payload))
            } finally { payload.fill(0) }
        }
        val binding = JSONObject().put("provider", "max").put("peer", peer)
            .put("url", "https://$address:$bindingPort/api/turn-binding").put("pin", server.adminCertPin)
            .put("grant", keys.getString("max"))
        TurnBindings(context).saveOwnMax(profile.id, peer, binding.toString())
        SettingsStore(context).saveTransportProvider(profile.id, "max")
    }
}

@Composable
internal fun VkOwnerDialog(server: ManagedServer, existingId: String? = null, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf(existingId ?: "vk-owner") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    MrttDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text(if (existingId == null) "Привязка VK" else "Обновить VK") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (existingId == null) OutlinedTextField(id, { id = it.take(64) }, label = { Text("ID аккаунта на VPS") },
                singleLine = true, shape = MaterialTheme.shapes.small)
            Text("Войдите в нужный VK. Новый ID добавит аккаунт; тот же ID обновит существующую привязку и сохранит ссылки.")
            TextButton(enabled = !busy, onClick = {
                VkAuthWebViewManager.clearVkAuthCookies()
                message = "Следующий вход откроет форму авторизации VK."
            }) { Text("Сменить аккаунт VK") }
            if (message.isNotBlank()) Text(message)
        }
    }, confirmButton = {
        TextButton(enabled = !busy && id.matches(Regex("[A-Za-z0-9_-]{1,64}")), onClick = {
            val idToSave = id
            scope.launch {
                busy = true
                try {
                    VkAuthWebViewManager.loginOnly(context).getOrThrow()
                    val token = VkAuthWebViewManager.obtainAccessToken(context).getOrThrow()
                    val bytes = JSONObject().put("transport", "vk").put("token", token)
                        .put("device_id", UUID.randomUUID().toString()).toString().toByteArray()
                    try {
                        withContext(Dispatchers.IO) {
                            ManagedServerSSH.connect(context, server).use { it.runRoot(providerImportCommand(idToSave), bytes) }
                        }
                    } finally { bytes.fill(0) }
                    message = "Аккаунт $idToSave сохранён на VPS."
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    message = "Не удалось сохранить аккаунт. Проверьте вход в VK и SSH-доступ."
                } finally { busy = false }
            }
        }) { Text(if (busy) "Сохранение…" else "Войти и сохранить") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Закрыть") } })
}

@Composable
internal fun ShareProviderDialog(server: ManagedServer, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var selected by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var preferred by remember { mutableStateOf("vk") }
    var name by remember { mutableStateOf(server.name.ifBlank { "MRTT" }) }
    var days by remember { mutableStateOf("30") }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    var refreshAccount by remember { mutableStateOf<Pair<String, String>?>(null) }
    val links = remember { mutableStateListOf<Pair<String, String>>() }

    LaunchedEffect(server.id) {
        try {
            accounts = withContext(Dispatchers.IO) {
                ManagedServerSSH.connect(context, server).use { ssh ->
                    val result = JSONObject(ssh.runRoot("$accountCommand --provider-list"))
                    result.keys().asSequence().associateWith(result::getString).toSortedMap()
                }
            }
            if (accounts.isEmpty()) message = "Сначала привяжите VK или MAX на этом VPS."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "Аккаунты недоступны. Обновите сервер и проверьте SSH."
        } finally { busy = false }
    }

    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("Раздать доступ MRTT") }, text = {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Выберите по одному аккаунту VK и MAX. Ссылка не содержит сессий.")
            accounts.forEach { (id, provider) ->
                Row {
                    FilterChip(selected = selected[provider] == id, enabled = !busy, onClick = {
                        selected = if (selected[provider] == id) selected - provider else selected + (provider to id)
                    }, label = { Text("${provider.uppercase()} · $id", maxLines = 1) }, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = { refreshAccount = provider to id }) { Text("Обновить") }
                }
            }
            if (selected.size > 1) {
                Text("Транспорт при импорте")
                ConnectionModeSwitch(listOf(ConnectionModeOption("vk", "VK"), ConnectionModeOption("max", "MAX")),
                    preferred, !busy, { preferred = it })
            }
            OutlinedTextField(name, { name = it.take(100) }, label = { Text("Название профиля") }, singleLine = true)
            OutlinedTextField(days, { days = it.filter(Char::isDigit).take(3) }, label = { Text("Срок доступа, дней") }, singleLine = true)
            if (message.isNotEmpty()) Text(message)
            if (links.isNotEmpty()) {
                TextButton(onClick = { copyAccessLink(context, links.last().second) }) { Text("Копировать последнюю mrtt://") }
                TextButton(onClick = { copyAccessLink(context, LegacyMrttLink.shareSubscription(server.name.ifBlank { "MRTT" }, links.toList())) }) {
                    Text("Копировать mrttsub:// (${links.size})")
                }
            }
        }
    }, confirmButton = {
        TextButton(enabled = !busy && selected.isNotEmpty() && (days.toIntOrNull() ?: 0) in 1..365 && links.size < 100,
            onClick = {
                val selection = selected
                val label = name.ifBlank { "MRTT" }
                val lifetime = days.toInt()
                val active = preferred.takeIf { it in selection } ?: selection.keys.first()
                scope.launch {
                    busy = true
                    try {
                        val link = issueAccessLink(context, server, selection, active, label, lifetime)
                        links.add(label to link)
                        copyAccessLink(context, link)
                        message = "Ссылка скопирована. Добавьте другие профили, если нужна подписка."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        message = "Не удалось выдать ссылку. Проверьте деплой, сертификат и SSH."
                    } finally { busy = false }
                }
            }) { Text(if (busy) "Подождите…" else "Создать ссылку") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Закрыть") } })
    refreshAccount?.let { (provider, id) ->
        if (provider == "max") MaxOwnerDialog(server, id) { refreshAccount = null }
        else VkOwnerDialog(server, id) { refreshAccount = null }
    }
}

private suspend fun issueAccessLink(context: Context, server: ManagedServer, accounts: Map<String, String>, active: String, name: String, days: Int): String {
    require(server.adminApiToken.isNotBlank() && server.adminCertPin.isNotBlank())
    val host = PeerAddress.host(server.ip).removeSurrounding("[", "]")
    val address = if (':' in host) "[$host]" else host
    val peer = "$address:${if (server.manualPortsEnabled) server.dtlsPort else 56000}"
    val endpoint = "https://$address:$bindingPort/api/turn-binding"
    AdminApiClient.configureServer(server.ip, server.adminCertPin)
    val issued = AdminApiClient.createPassword(server.ip, bindingPort, server.adminApiToken, "", days, 1, name)
    val password = (issued as? AdminApiClient.Result.Success)?.value?.password ?: error("failed to create connection access")
    try {
        val keys = withContext(Dispatchers.IO) {
            val body = JSONObject().put("accounts", JSONArray(accounts.values.toList())).put("peer", peer).put("days", days)
                .put("password", password)
            ManagedServerSSH.connect(context, server).use { ssh ->
                JSONObject(ssh.runRoot("$accountCommand --turn-bindings /etc/wdtt/turn-bindings.json --issue-turn-binding", body.toString().toByteArray()))
            }
        }
        val grants = accounts.keys.map { provider ->
            TurnBindingConfig.parse(JSONObject().put("provider", provider).put("peer", peer).put("url", endpoint)
                .put("grant", keys.getString(provider)).put("pin", server.adminCertPin).toString())
        }
        return LegacyMrttLink.shareProfile(name, password, ProfileTurnBindings(active, grants, defaultTunnel = true))
    } catch (error: Exception) {
        withContext(kotlinx.coroutines.NonCancellable) {
            AdminApiClient.deletePassword(server.ip, bindingPort, server.adminApiToken, password)
        }
        throw error
    }
}

private fun copyAccessLink(context: Context, link: String) {
    val clip = ClipData.newPlainText("MRTT", link)
    if (android.os.Build.VERSION.SDK_INT >= 24) clip.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
