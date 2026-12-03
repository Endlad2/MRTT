package com.wdtt.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wdtt.client.ui.mrttGlass
import com.wdtt.client.ui.MrttDialog

@Composable
internal fun ConnectionHome(
    settingsStore: SettingsStore,
    openProfiles: () -> Unit,
    onConnectRequested: () -> Unit,
) {
    val context = LocalContext.current
    val peer by settingsStore.peer.collectAsStateWithLifecycle(initialValue = null)
    val profileName by settingsStore.currentProfileName.collectAsStateWithLifecycle(initialValue = "")
    val profileId by settingsStore.currentProfileId.collectAsStateWithLifecycle(initialValue = "")
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val starting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val reconnecting by TunnelManager.isReconnecting.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val busy = starting || reconnecting
    val action = when {
        running || busy -> "Отключить"
        else -> "Подключить"
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val orbSize = minOf(330.dp, maxWidth, (maxHeight - if (running) 140.dp else 55.dp).coerceAtLeast(92.dp))
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ConnectionOrb(running, busy, action, Modifier.size(orbSize)) {
                    when {
                        running || busy -> TunnelControl.stop(context)
                        profileId.isBlank() || peer.isNullOrBlank() ->
                            android.widget.Toast.makeText(context, "Сначала выберите профиль", android.widget.Toast.LENGTH_SHORT).show()
                        else -> MainActivity.currentActivity?.prepareVpnThen {
                            onConnectRequested()
                            TunnelControl.startFromSavedSettings(context)
                        }
                    }
                }
                Text(
                    when {
                        reconnecting -> "Переподключение"
                        starting -> "Подключение"
                        running -> "Подключено"
                        else -> "Отключено"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (running || busy) colors.primary else colors.onSurfaceVariant,
                )
                ConnectionUptime()
                if (running) TrafficChart()
                if (running || busy) {
                    val workers by TunnelManager.activeWorkers.collectAsStateWithLifecycle()
                    Text("Воркеров: $workers", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }
        val profileShape = RoundedCornerShape(24.dp)
        val chosen = profileId.isNotBlank() && profileName.isNotBlank()
        Surface(onClick = openProfiles, modifier = Modifier.fillMaxWidth().mrttGlass(profileShape),
            shape = profileShape, color = Color.Transparent, contentColor = colors.onSurface) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Text(if (chosen) profileName else "Профиль не выбран", style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (chosen) peer.orEmpty() else "Нажмите, чтобы выбрать", style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ConnectionUptime() {
    val since by TunnelManager.connectedSinceMs.collectAsStateWithLifecycle()
    var seconds by remember(since) { mutableStateOf(0L) }
    LaunchedEffect(since) {
        while (since > 0) {
            seconds = ((System.currentTimeMillis() - since) / 1000).coerceAtLeast(0)
            delay(1000)
        }
    }
    Text(String.format(Locale.getDefault(), "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60),
        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f))
}

@Composable
internal fun BindingDialog(profileId: String, peer: String, initialProvider: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf(initialProvider) }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val bindings = remember(context) { TurnBindings(context) }
    var linked by remember(bindings, profileId, peer) { mutableStateOf(false) }
    LaunchedEffect(bindings, profileId, peer) { linked = bindings.hasBinding(profileId, peer) }
    MrttDialog(
        onDismissRequest = onClose,
        title = { Text("Серверная привязка") },
        text = {
            Column(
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
                    shape = MaterialTheme.shapes.small,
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
private fun TrafficChart() {
    val samples by TunnelManager.trafficRates.collectAsStateWithLifecycle()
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
