package com.wdtt.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.wdtt.client.ManagedServer
import com.wdtt.client.AdminApiClient
import com.wdtt.client.PeerAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ServerCascadeDialog(entry: ManagedServer, servers: List<ManagedServer>, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exit by remember { mutableStateOf<ManagedServer?>(null) }
    var endpoint by remember { mutableStateOf("") }
    var configured by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun apply(action: String) {
        val selected = exit
        busy = true
        scope.launch {
            try {
                val status = withContext(Dispatchers.IO) {
                    val script = context.assets.open("cascade-deploy.sh").bufferedReader().use { it.readText() }
                    fun quoted(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"
                    ManagedServerSSH.connect(context, entry).use { ssh ->
                        val command = "bash -c ${quoted(script)} mrtt-cascade"
                        if (action != "install") return@use ssh.runRoot("$command $action")
                        val target = requireNotNull(selected)
                        val host = PeerAddress.host(target.ip)
                        val port = if (target.manualPortsEnabled) target.dtlsPort else 56000
                        require(host.matches(Regex("[A-Za-z0-9.-]{1,253}")) && port in 1..65535)
                        require(!host.equals(PeerAddress.host(entry.ip), ignoreCase = true))
                        ManagedServerSSH.connect(context, target).use {
                            it.runRoot("systemctl is-active --quiet wdtt && ip link show mrttraw0 >/dev/null && " +
                                "pid=\$(systemctl show -p MainPID --value wdtt) && " +
                                "ss -H -lunp 'sport = :$port' | grep -Fq \"pid=\$pid,\" && " +
                                "test ! -f /etc/systemd/system/mrtt-cascade.service")
                        }
                        val peer = "$host:$port"
                        val architecture = when (ssh.runRoot("uname -m")) {
                            "x86_64" -> "amd64"
                            "aarch64", "arm64" -> "arm64"
                            "armv7l", "armv8l" -> "armv7"
                            else -> error("Архитектура входного VPS не поддерживается")
                        }
                        val stage = ssh.runRoot("umask 077; mktemp -d /etc/.mrtt-cascade.XXXXXXXX")
                        check(stage.matches(Regex("/etc/\\.mrtt-cascade\\.[A-Za-z0-9]{8}")))
                        try {
                            val binary = context.assets.open("cascade-linux-$architecture").use { it.readBytes() }
                            ssh.runRoot("umask 077; cat > '$stage/client'; chmod 700 '$stage/client'", binary, 180_000)
                            val route = context.assets.open("cascade.sh").use { it.readBytes() }
                            ssh.runRoot("umask 077; cat > '$stage/route'; chmod 700 '$stage/route'", route)
                            AdminApiClient.configureServer(target.ip, target.adminCertPin)
                            val name = "Каскад · ${entry.name.ifBlank { entry.ip }}"
                            val access = AdminApiClient.createPassword(target.ip, 56002, target.adminApiToken, "", 365, 1, name)
                            val password = (access as? AdminApiClient.Result.Success)?.value?.password
                                ?: error("Не удалось создать доступ на выходном VPS")
                            val secret = password.toByteArray()
                            val device = "mrtt-cascade-" + java.util.UUID.randomUUID().toString().replace("-", "")
                            try {
                                ssh.runRoot("umask 077; cat > '$stage/password'", secret)
                            } catch (e: Exception) {
                                withContext(kotlinx.coroutines.NonCancellable) {
                                    AdminApiClient.deletePassword(target.ip, 56002, target.adminApiToken, password)
                                }
                                throw e
                            } finally {
                                secret.fill(0)
                            }
                            ssh.runRoot("$command install '$stage' '$peer' '$device'")
                            ssh.runRoot("$command status")
                        } finally {
                            runCatching { ssh.runRoot("rm -f -- '$stage/client' '$stage/route' '$stage/password'; rmdir -- '$stage'") }
                        }
                    }
                }
                val lines = status.lines()
                endpoint = lines.getOrNull(1).orEmpty()
                configured = lines.firstOrNull() in listOf("active", "blocked")
                message = when (lines.firstOrNull()) {
                    "active" -> "Каскад работает. Трафик выходит через второй VPS."
                    "blocked" -> "Выход недоступен. Прямой выход заблокирован."
                    "disabled" -> "Каскад выключен."
                    else -> "Каскад выключен. Обычная маршрутизация восстановлена."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "Не удалось настроить каскад. Проверьте SSH и установку MRTT на обоих VPS."
            } finally {
                busy = false
                confirmRemove = false
            }
        }
    }

    LaunchedEffect(entry.id) { apply("status") }
    val exits = servers.filter { it.id != entry.id && !PeerAddress.host(it.ip).equals(PeerAddress.host(entry.ip), true) && it.adminCertPin.isNotBlank() }

    MrttDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Каскад · ${entry.name.ifBlank { entry.ip }}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (confirmRemove) "Выключить каскад и разрешить обычный выход через входной VPS?"
                else "Выходной VPS")
                if (!confirmRemove) {
                    if (exits.isEmpty()) Text("Сначала добавьте второй VPS и установите на него MRTT.", style = MaterialTheme.typography.bodySmall)
                    exits.forEach { server ->
                        val port = if (server.manualPortsEnabled) server.dtlsPort else 56000
                        FilterChip(selected = exit?.id == server.id, enabled = !busy, onClick = { exit = server },
                            modifier = Modifier.fillMaxWidth(), label = {
                                Column {
                                    Text(server.name.ifBlank { server.ip })
                                    Text("${server.ip}:$port", style = MaterialTheme.typography.bodySmall)
                                }
                            })
                    }
                    if (endpoint.isNotEmpty()) Text("Адрес выходного VPS: $endpoint", style = MaterialTheme.typography.bodyMedium)
                    TextButton(enabled = !busy && configured, onClick = { confirmRemove = true }) { Text("Выключить для всех") }
                }
                if (message.isNotEmpty()) Text(message)
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && (confirmRemove || exit != null),
                onClick = { apply(if (confirmRemove) "remove" else "install") },
            ) { Text(if (busy) "Выполняется…" else if (confirmRemove) "Выключить" else "Включить для всех") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { if (confirmRemove) confirmRemove = false else onClose() }) { Text("Отмена") } },
    )
}

/** Вкладка «Каскад» экрана сервера: что сейчас выходной IP и кнопка настройки. */
@Composable
internal fun ServerCascadeSection(entry: ManagedServer, servers: List<ManagedServer>) {
    val context = LocalContext.current
    var opened by remember { mutableStateOf(false) }
    var status by remember(entry.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(entry.id, opened) {
        if (opened) return@LaunchedEffect
        status = null
        status = try {
            val output = withContext(Dispatchers.IO) {
                val script = context.assets.open("cascade-deploy.sh").bufferedReader().use { it.readText() }
                ManagedServerSSH.connect(context, entry).use {
                    it.runRoot("bash -c '" + script.replace("'", "'\"'\"'") + "' mrtt-cascade status")
                }
            }
            val lines = output.lines()
            val peer = lines.getOrNull(1).orEmpty()
            val exit = servers.firstOrNull { PeerAddress.host(it.ip) == peer.substringBeforeLast(':') }
                ?.let { it.name.ifBlank { it.ip } } ?: peer
            when (lines.firstOrNull()) {
                "active" -> "Включён: клиенты выходят в интернет через $exit."
                "blocked" -> "Включён, но $exit не отвечает. Выход закрыт, пока связь не восстановится."
                else -> "Выключен: клиенты выходят в интернет через этот сервер."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "Не удалось узнать состояние каскада. Проверьте SSH и установку MRTT."
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppSectionCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Каскад", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(status ?: "Проверяем каскад…", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Сервер подключается к выходному VPS по протоколу MRTT напрямую, без TURN. Выходной IP меняется у всех конфигов этого сервера.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = { opened = true }, enabled = status != null, shape = CircleShape, modifier = Modifier.fillMaxWidth()) {
                Text("Настроить каскад")
            }
        }
    }
    if (opened) ServerCascadeDialog(entry, servers) { opened = false }
}
