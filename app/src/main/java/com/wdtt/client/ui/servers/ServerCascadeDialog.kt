package com.wdtt.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.wdtt.client.ManagedServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ServerCascadeDialog(entry: ManagedServer, servers: List<ManagedServer>, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exit by remember { mutableStateOf<ManagedServer?>(null) }
    var port by remember { mutableStateOf("56003") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun apply(action: String) {
        val selected = exit
        val rawPort = port.toIntOrNull()
        val passwordText = password
        val secret = password.toByteArray()
        busy = true
        scope.launch {
            try {
                val status = withContext(Dispatchers.IO) {
                    val script = context.assets.open("cascade-deploy.sh").bufferedReader().use { it.readText() }
                    fun quoted(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"
                    if (action == "install") {
                        requireNotNull(selected)
                        require(rawPort != null && rawPort in 1..65535)
                        require(selected.ip.matches(Regex("[A-Za-z0-9.-]{1,253}")) && selected.ip != entry.ip)
                        require(secret.size in 1..256 && passwordText.trim() == passwordText &&
                            passwordText.none { it == '|' || it.isISOControl() })
                        ManagedServerSSH.connect(context, selected).use {
                            it.runRoot("systemctl is-active --quiet wdtt && ip link show wdttraw0 >/dev/null && ss -H -lun 'sport = :$rawPort' | grep -q .")
                        }
                    }
                    ManagedServerSSH.connect(context, entry).use { ssh ->
                        val command = "bash -c ${quoted(script)} mrtt-cascade"
                        if (action != "install") return@use ssh.runRoot("$command $action")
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
                            ssh.runRoot("umask 077; cat > '$stage/password'", secret)
                            ssh.runRoot("$command install '$stage' '${selected!!.ip}:$rawPort'")
                        } finally {
                            runCatching { ssh.runRoot("rm -f -- '$stage/client' '$stage/route' '$stage/password'; rmdir -- '$stage'") }
                        }
                    }
                }
                message = when (status) {
                    "active" -> "Каскад работает. Трафик выходит через второй VPS."
                    "blocked" -> "Выход недоступен. Прямой выход заблокирован."
                    "disabled" -> "Каскад выключен."
                    else -> "Каскад выключен. Обычная маршрутизация восстановлена."
                }
                if (action == "install") password = ""
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "Не удалось выполнить операцию. Проверьте SSH и raw-IP на выходном VPS, затем нажмите «Состояние»."
            } finally {
                secret.fill(0)
                busy = false
                confirmRemove = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Каскад · ${entry.name.ifBlank { entry.ip }}") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text(if (confirmRemove) "Выключить каскад и разрешить обычный выход через входной VPS?"
                else "Выберите выходной VPS с уже включённым raw-IP и укажите выделенный пароль подключения.")
                if (!confirmRemove) {
                    servers.filter { it.id != entry.id && it.ip != entry.ip }.forEach { server ->
                        TextButton(enabled = !busy, onClick = { exit = server }) {
                            Text((if (exit?.id == server.id) "✓ " else "") + server.name.ifBlank { server.ip })
                        }
                    }
                    OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) },
                        enabled = !busy, singleLine = true, label = { Text("UDP-порт raw-IP") })
                    OutlinedTextField(password, { password = it.take(256) }, enabled = !busy,
                        singleLine = true, label = { Text("Пароль выхода") },
                        visualTransformation = PasswordVisualTransformation())
                    TextButton(enabled = !busy, onClick = { apply("status") }) { Text("Состояние") }
                    TextButton(enabled = !busy, onClick = { confirmRemove = true }) { Text("Выключить каскад") }
                }
                if (message.isNotEmpty()) Text(message)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (confirmRemove || exit != null && password.isNotBlank() && (port.toIntOrNull() ?: 0) in 1..65535),
                onClick = { apply(if (confirmRemove) "remove" else "install") },
            ) { Text(if (busy) "Выполняется…" else if (confirmRemove) "Выключить" else "Включить каскад") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { if (confirmRemove) confirmRemove = false else onClose() }) { Text("Отмена") } },
    )
}
