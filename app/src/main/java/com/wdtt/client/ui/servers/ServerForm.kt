package com.wdtt.client.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.DeployManager
import com.wdtt.client.ManagedServer
import com.wdtt.client.ServersStore
import com.wdtt.client.TunnelService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ServerForm(serverId: String?, onSave: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { ServersStore(context) }
    val servers by store.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    val server = servers.firstOrNull { it.id == serverId }
    if (serverId != null && server == null) return
    val initial = server ?: ManagedServer(
        id = "", name = "", ip = "", sshLogin = "root", sshPassword = "", sshUseKey = false,
        sshPrivateKey = "", sshKeyPassphrase = "", sshKeyName = "", sshPort = "22",
        dns1 = "1.1.1.1", dns2 = "1.0.0.1", adminPassword = "",
    )
    var form by remember(serverId) { mutableStateOf(initial) }
    var udp by remember(serverId) { mutableStateOf(initial.dtlsPort.toString()) }
    var wg by remember(serverId) { mutableStateOf(initial.wgPort.toString()) }
    var advanced by remember(serverId) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val ports = listOf(form.sshPort, udp, wg).map { it.toIntOrNull() ?: 0 }
    val valid = form.ip.isNotBlank() && form.sshLogin.isNotBlank() &&
        ports.all { it in 1..65535 } && ports[1] != ports[2] &&
        form.adminPassword.length in 1..256 && form.adminPassword.trim() == form.adminPassword &&
        form.adminPassword.none { it == '|' || it.isISOControl() } &&
        (if (form.sshUseKey) form.sshPrivateKey.isNotBlank() else form.sshPassword.isNotEmpty())
    MrttDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(if (serverId == null) "Новый сервер" else "Сервер", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ServerField(form.name, { form = form.copy(name = it) }, "Название (необязательно)")
                ServerField(form.ip, { form = form.copy(ip = it.filterNot(Char::isWhitespace)) }, "IP или домен VPS")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ServerField(form.sshLogin, { form = form.copy(sshLogin = it.filterNot(Char::isWhitespace)) }, "SSH-логин", Modifier.weight(1f))
                    ServerField(form.sshPort, { form = form.copy(sshPort = it.filter(Char::isDigit).take(5)) }, "SSH-порт", Modifier.weight(.7f))
                }
                ConnectionModeSwitch(listOf(ConnectionModeOption("password", "Пароль"), ConnectionModeOption("key", "SSH-ключ")),
                    if (form.sshUseKey) "key" else "password", !saving, { form = form.copy(sshUseKey = it == "key") })
                if (form.sshUseKey) {
                    OutlinedTextField(form.sshPrivateKey, { form = form.copy(sshPrivateKey = it) },
                         label = { Text("Приватный ключ (PEM / OpenSSH)") }, minLines = 3, maxLines = 5,
                         shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
                    ServerField(form.sshKeyPassphrase, { form = form.copy(sshKeyPassphrase = it) }, "Пароль ключа (если есть)", secret = true)
                } else {
                    ServerField(form.sshPassword, { form = form.copy(sshPassword = it) }, "SSH-пароль", secret = true)
                }
                ServerField(udp, { udp = it.filter(Char::isDigit).take(5) }, "UDP-порт")
                ServerField(form.adminPassword, { form = form.copy(adminPassword = it) }, "Пароль владельца", secret = true)
                TextButton(onClick = { advanced = !advanced }) { Text("Дополнительные параметры") }
                AnimatedVisibility(advanced, enter = expandVertically(), exit = shrinkVertically()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ServerField(wg, { wg = it.filter(Char::isDigit).take(5) }, "Порт WireGuard")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ServerField(form.dns1, { form = form.copy(dns1 = it) }, "DNS 1", Modifier.weight(1f))
                        ServerField(form.dns2, { form = form.copy(dns2 = it) }, "DNS 2", Modifier.weight(1f))
                    }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = valid && !saving, shape = CircleShape, onClick = {
                saving = true
                val updated = form.copy(name = form.name.trim(), dtlsPort = ports[1], wgPort = ports[2],
                    manualPortsEnabled = initial.manualPortsEnabled || ports[1] != 56000 || ports[2] != 56001)
                scope.launch {
                    try {
                        val id = if (serverId == null) store.addServer(updated).id else {
                            store.updateServer(updated)
                            serverId
                        }
                        onSave(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(context, "Не удалось сохранить сервер", Toast.LENGTH_SHORT).show()
                    } finally { saving = false }
                }
            }) { Text("Сохранить") }
        },
        dismissButton = { OutlinedButton(enabled = !saving, shape = CircleShape, onClick = onClose) { Text("Отмена") } },
    )
}

@Composable
private fun ServerField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth(), secret: Boolean = false) {
    OutlinedTextField(value, onChange, modifier = modifier, label = { Text(label, maxLines = 1) }, singleLine = true, shape = CircleShape,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
internal fun ServerInstallDialog(server: ManagedServer, uninstall: Boolean = false, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf(false) }
    val otherDeploy by DeployManager.isDeploying.collectAsStateWithLifecycle()
    var outcome by remember { mutableStateOf<DeployOutcome?>(null) }
    BackHandler(enabled = progress) {}
    MrttDialog(
        onDismissRequest = { if (!progress) onClose() },
        title = { Text(if (uninstall) "Удаление MRTT" else "Установка MRTT") },
        text = {
            if (progress || outcome != null) MultiDeployStatusRow(server.name.ifBlank { server.ip }, outcome ?: DeployOutcome.InProgress, true)
            else Text(if (uninstall) "Удалить MRTT с ${server.ip}?" else "Установить или обновить MRTT на ${server.ip}?")
        },
        confirmButton = {
            if (!progress) TextButton(enabled = !otherDeploy || outcome is DeployOutcome.Success, onClick = {
                if (outcome is DeployOutcome.Success) { onClose(); return@TextButton }
                scope.launch {
                    progress = true
                    outcome = null
                    val app = context.applicationContext
                    try {
                        DeployManager.init(app)
                        app.startForegroundService(Intent(app, TunnelService::class.java).apply { action = "DEPLOY_START" })
                        if (uninstall) {
                            DeployManager.startDeploy()
                            withContext(Dispatchers.IO) {
                                val script = app.assets.open("deploy.sh").use { it.readBytes() }
                                val sshPort = server.sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22
                                ManagedServerSSH.connect(app, server).use { ssh ->
                                    ssh.runRoot("WDTT_DTLS_PORT=${server.dtlsPort} WDTT_WG_PORT=${server.wgPort} WDTT_SSH_PORT=$sshPort bash -s -- uninstall", script)
                                }
                            }
                            outcome = DeployOutcome.Success
                        } else performMultiDeploy(app, listOf(server), {}, { _, result -> outcome = result })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        outcome = DeployOutcome.Failed("Операция не выполнена")
                    } finally {
                        if (uninstall) DeployManager.stopDeploy()
                        runCatching { app.startService(Intent(app, TunnelService::class.java).apply { action = "DEPLOY_STOP" }) }
                        progress = false
                    }
                }
            }) { Text(when (outcome) {
                is DeployOutcome.Success -> "Готово"
                is DeployOutcome.Failed -> "Ещё раз"
                else -> if (uninstall) "Удалить" else "Установить"
            }) }
        },
        dismissButton = { TextButton(enabled = !progress, onClick = onClose) { Text("Закрыть") } },
    )
}
