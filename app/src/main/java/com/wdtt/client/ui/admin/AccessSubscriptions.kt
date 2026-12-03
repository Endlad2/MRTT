package com.wdtt.client.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.wdtt.client.AdminApiClient
import com.wdtt.client.LegacyMrttLink
import com.wdtt.client.ManagedServer
import com.wdtt.client.SecureStringStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private data class AccessSubscription(val id: String, val name: String, val passwords: Set<String>)

@Composable
internal fun AccessSubscriptions(server: ManagedServer, profiles: List<AdminApiClient.AdminPassword>, createOnEntry: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var subscriptions by remember(server.id) { mutableStateOf<List<AccessSubscription>?>(null) }
    var editing by remember(server.id) { mutableStateOf<AccessSubscription?>(null) }
    var message by remember(server.id) { mutableStateOf("") }
    var saving by remember(server.id) { mutableStateOf(false) }
    val storage = remember(server.id) { context.getSharedPreferences("managed_subscriptions", Context.MODE_PRIVATE) }
    val secrets = remember(context) { SecureStringStore(context) }

    LaunchedEffect(server.id) {
        runCatching {
            withContext(Dispatchers.IO) {
                val encrypted = storage.getString(server.id, null) ?: return@withContext emptyList()
                val data = JSONArray(checkNotNull(secrets.decrypt(encrypted)))
                List(data.length()) { index ->
                    val item = data.getJSONObject(index)
                    val members = item.getJSONArray("members")
                    AccessSubscription(item.getString("id"), item.getString("name"),
                        List(members.length(), members::getString).toSet())
                }
            }
        }.onSuccess {
            subscriptions = it
            if (createOnEntry) editing = AccessSubscription(UUID.randomUUID().toString(), "", emptySet())
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            message = "Не удалось прочитать подписки."
        }
    }

    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Button(enabled = subscriptions != null, onClick = { editing = AccessSubscription(UUID.randomUUID().toString(), "", emptySet()) },
                modifier = Modifier.fillMaxWidth(), shape = CircleShape) { Text("Создать подписку") }
        }
        if (message.isNotBlank()) item { Text(message, color = MaterialTheme.colorScheme.error) }
        if (subscriptions?.isEmpty() == true) item { Text("Подписок пока нет") }
        items(subscriptions.orEmpty(), key = { it.id }) { subscription ->
            val members = profiles.filter { it.password in subscription.passwords }
            AppSectionCard(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(subscription.name, style = MaterialTheme.typography.titleMedium)
                Text("Профилей: ${members.size}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { editing = subscription }) { Text("Изменить") }
                    TextButton(enabled = members.isNotEmpty(), onClick = {
                        val port = if (server.manualPortsEnabled) server.dtlsPort else 56000
                        scope.launch {
                            try {
                                val link = withContext(Dispatchers.IO) {
                                    val links = members.map { entry ->
                                        entry.label to (managedAccessLink(context, server.id, entry.password) ?: accessProfileLink(entry, server.ip, port))
                                    }
                                    LegacyMrttLink.shareSubscription(subscription.name, links)
                                }
                                copyAccessLink(context, link)
                                message = ""
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { message = "Не удалось собрать ссылку подписки." }
                        }
                    }) { Text("Копировать ссылку") }
                }
            }
        }
    }

    editing?.let { initial ->
        key(initial.id) {
            var name by remember { mutableStateOf(initial.name) }
            var members by remember { mutableStateOf(initial.passwords) }
            MrttDialog(onDismissRequest = { if (!saving) editing = null }, title = { Text("Подписка MRTT") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it.take(100) }, label = { Text("Название") }, singleLine = true)
                    for (profile in profiles) {
                        val selected = profile.password in members
                        Row(Modifier.fillMaxWidth().toggleable(selected, enabled = !saving, role = Role.Checkbox, onValueChange = { checked ->
                            members = if (checked) members + profile.password else members - profile.password
                        }), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(selected, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                            Text(profile.label.ifBlank { "Профиль MRTT" })
                        }
                    }
                    if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
                }
            }, confirmButton = {
                Button(enabled = !saving && name.isNotBlank(), onClick = {
                    val updated = subscriptions.orEmpty().filterNot { it.id == initial.id } + initial.copy(name = name.trim(), passwords = members)
                    saving = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                val data = JSONArray()
                                for (item in updated) data.put(JSONObject().put("id", item.id).put("name", item.name).put("members", JSONArray(item.passwords.toList())))
                                check(storage.edit().putString(server.id, secrets.encrypt(data.toString())).commit())
                            }
                            subscriptions = updated
                            editing = null
                            message = ""
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { message = "Не удалось сохранить подписку." }
                        finally { saving = false }
                    }
                }) { Text("Сохранить") }
            }, dismissButton = { TextButton(enabled = !saving, onClick = { editing = null }) { Text("Отмена") } })
        }
    }
}
