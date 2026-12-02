package com.wdtt.client

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ConnectionHome(
    settingsStore: SettingsStore,
    openProfiles: () -> Unit,
    onConnectRequested: () -> Unit,
) {
    val context = LocalContext.current
    val peer by settingsStore.peer.collectAsStateWithLifecycle(initialValue = null)
    val profileId by settingsStore.currentProfileId.collectAsStateWithLifecycle(initialValue = "")
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val starting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val reconnecting by TunnelManager.isReconnecting.collectAsStateWithLifecycle()
    val stats by TunnelManager.stats.collectAsStateWithLifecycle()
    val traffic by TunnelManager.trafficRates.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val busy = starting || reconnecting
    var showBinding by remember { mutableStateOf(false) }
    val action = when {
        running || busy -> "Отключить"
        peer.isNullOrBlank() -> "Выбрать профиль"
        else -> "Подключить"
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            onClick = {
                when {
                    running || busy -> TunnelControl.stop(context)
                    peer.isNullOrBlank() -> openProfiles()
                    else -> MainActivity.currentActivity?.prepareVpnThen {
                        onConnectRequested()
                        TunnelControl.startFromSavedSettings(context)
                    }
                }
            },
            enabled = peer != null || running || busy,
            shape = CircleShape,
            color = if (running) colors.primary else colors.surface,
            contentColor = if (running) colors.onPrimary else colors.primary,
            border = BorderStroke(1.dp, colors.outlineVariant),
            modifier = Modifier.size(152.dp),
        ) {
            androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(64.dp), strokeWidth = 2.dp)
                }
                Icon(Icons.Filled.PowerSettingsNew, contentDescription = action, modifier = Modifier.size(44.dp))
            }
        }
        Text(
            when {
                reconnecting -> "Переподключение…"
                starting -> "Подключение…"
                running -> "Подключено"
                else -> "Отключено"
            },
            style = MaterialTheme.typography.titleLarge,
        )
        TextButton(onClick = openProfiles) { Text(peer.orEmpty().ifBlank { "Выбрать профиль" }) }
        TextButton(onClick = { showBinding = true }, enabled = !running && !busy && profileId.isNotBlank() && !peer.isNullOrBlank()) {
            Text("Серверная привязка VK / MAX")
        }
        if (running) {
            TrafficChart(traffic)
            Text(stats, color = colors.onSurfaceVariant)
        }
    }
    if (showBinding) BindingDialog(profileId, peer.orEmpty()) { showBinding = false }
}

@Composable
private fun BindingDialog(profileId: String, peer: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf("vk") }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val bindings = remember(context) { TurnBindings(context) }
    var linked by remember(bindings, profileId, peer) { mutableStateOf(bindings.hasBinding(profileId, peer)) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Серверная привязка") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = { provider = "vk" }) {
                    Text(if (provider == "vk") "✓ Серверная привязка VK" else "Серверная привязка VK")
                }
                TextButton(onClick = { provider = "max" }) {
                    Text(if (provider == "max") "✓ Серверная привязка MAX" else "Серверная привязка MAX")
                }
                Text("Импортируйте JSON от владельца сервера для выбранного профиля ($peer). Ранее импортированные по адресу привязки нужно импортировать заново.")
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(4096) },
                    label = { Text("Конфигурация привязки") },
                    visualTransformation = PasswordVisualTransformation(),
                    maxLines = 4,
                )
                if (message.isNotEmpty()) Text(message)
                if (linked) {
                    TextButton(onClick = {
                        scope.launch {
                            message = withContext(Dispatchers.IO) {
                                runCatching { bindings.remove(profileId, peer) }
                                    .fold({ "Привязка удалена для $peer" }, { "Не удалось удалить привязку" })
                            }
                            linked = bindings.hasBinding(profileId, peer)
                        }
                    }) { Text("Удалить привязку: $peer") }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    val configText = input
                    val selectedProvider = provider
                    scope.launch {
                        message = withContext(Dispatchers.IO) {
                            runCatching { bindings.save(profileId, peer, configText, selectedProvider) }
                                .fold({ "${it.label} сохранена для ${it.peer}" }, { "Не удалось импортировать конфигурацию выбранного режима" })
                        }
                        linked = bindings.hasBinding(profileId, peer)
                        input = ""
                        saving = false
                    }
                },
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Закрыть") } },
    )
}

@Composable
private fun TrafficChart(samples: List<Pair<Long, Long>>) {
    val (download, upload) = samples.lastOrNull() ?: (0L to 0L)
    val colors = MaterialTheme.colorScheme
    val downloadColor = colors.primary
    val uploadColor = colors.outline
    val available = samples.maxOfOrNull { maxOf(it.first, it.second) }?.coerceAtLeast(1L) ?: 1L
    Text(
        String.format(Locale.getDefault(), "↓ %.2f   ↑ %.2f Мбит/с", download * 0.000008, upload * 0.000008),
        style = MaterialTheme.typography.bodyMedium,
    )
    Canvas(Modifier.fillMaxWidth().height(64.dp)) {
        fun line(uploadLine: Boolean): Path {
            val path = Path()
            val step = size.width / 39
            samples.forEachIndexed { index, sample ->
                val value = if (uploadLine) sample.second else sample.first
                val x = size.width - (samples.lastIndex - index) * step
                val y = size.height - size.height * (value.toDouble() / available).toFloat()
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            return path
        }
        drawPath(line(true), uploadColor, style = Stroke(1.5.dp.toPx()))
        drawPath(line(false), downloadColor, style = Stroke(2.dp.toPx()))
    }
}
