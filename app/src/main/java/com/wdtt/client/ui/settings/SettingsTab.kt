package com.wdtt.client.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val connectionModes = listOf(
    SettingsStore.CONNECTION_MODE_VPN to "WireGuard",
    SettingsStore.CONNECTION_MODE_RAWTUN to "Raw IP",
    SettingsStore.CONNECTION_MODE_SOCKS to "SOCKS5",
)

@Composable
internal fun SettingsTab(onOpenProfiles: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { SettingsStore(context) }
    val profiles = remember(context) { ProfilesStore(context) }
    val scope = rememberCoroutineScope()
    val profileId by store.currentProfileId.collectAsStateWithLifecycle(initialValue = "")
    val peer by store.peer.collectAsStateWithLifecycle(initialValue = "")
    val mode by store.connectionMode.collectAsStateWithLifecycle(initialValue = SettingsStore.CONNECTION_MODE_VPN)
    val manualPorts by store.manualPortsEnabled.collectAsStateWithLifecycle(initialValue = false)
    val rawPort by store.serverRawPort.collectAsStateWithLifecycle(initialValue = 56003)
    val dtlsPort by store.serverDtlsPort.collectAsStateWithLifecycle(initialValue = 56000)
    val directPort by store.serverDirectPort.collectAsStateWithLifecycle(initialValue = 56002)
    val direct by store.noDtlsEnabled.collectAsStateWithLifecycle(initialValue = false)
    val turn by store.turnTransport.collectAsStateWithLifecycle(initialValue = SettingsStore.TURN_TRANSPORT_UDP)
    val workers by store.workersPerHash.collectAsStateWithLifecycle(initialValue = 9)
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val starting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val reconnecting by TunnelManager.isReconnecting.collectAsStateWithLifecycle()
    val enabled = !running && !starting && !reconnecting
    val endpoint = if (peer.isBlank()) "" else when {
        mode == SettingsStore.CONNECTION_MODE_RAWTUN -> PeerAddress.withPort(peer, if (manualPorts) rawPort else 56003)
        direct -> PeerAddress.withPort(peer, if (manualPorts) directPort else 56002)
        else -> PeerAddress.ensurePort(peer, if (manualPorts) dtlsPort else 56000)
    }
    val ready = profileId.isNotBlank() && endpoint.isNotBlank()
    var bindingDialog by remember(profileId, endpoint) { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val bindingResult by key(profileId, endpoint) {
        produceState<Result<ProfileTurnBindings?>?>(null, revision) {
            value = withContext(Dispatchers.IO) { runCatching { TurnBindings(context).storedOptions(profileId, endpoint) } }
        }
    }
    val bindings = bindingResult?.getOrNull()
    val binding = bindings?.takeIf { it.serverSelected }?.active
    val provider = binding?.provider ?: "vk"
    val bindingMatches = bindings?.active?.peer == endpoint
    var message by remember { mutableStateOf("") }
    var loginBusy by remember { mutableStateOf(false) }
    var checking by remember(profileId, endpoint) { mutableStateOf(false) }
    var vkSignedIn by remember { mutableStateOf(VkAuthWebViewManager.hasVkSessionCookie()) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppSectionCard(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Транспорт", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("vk" to "VK", "max" to "MAX").forEach { (id, label) ->
                    FilterChip(
                        selected = provider == id, enabled = enabled, shape = CircleShape,
                        modifier = Modifier.weight(1f),
                        label = { Text(label, fontWeight = if (provider == id) FontWeight.Bold else FontWeight.Medium) },
                        onClick = {
                            if (!ready) message = "Сначала выберите профиль со ссылкой MRTT."
                            else if (provider != id) scope.launch {
                                val changed = withContext(Dispatchers.IO) {
                                    runCatching { TurnBindings(context).select(profileId, endpoint, id) }.getOrDefault(false)
                                }
                                if (changed) {
                                    message = ""
                                    revision++
                                } else message = "В этом профиле нет доступа ${id.uppercase()} на текущий адрес. Импортируйте ссылку от владельца."
                            }
                        },
                    )
                }
            }
            Text("Аккаунт для подключения", style = MaterialTheme.typography.labelLarge)
            ConnectionModeSwitch(
                options = listOf(ConnectionModeOption("own", "Свой аккаунт"), ConnectionModeOption("server", "Серверная привязка")),
                selected = if (binding == null) "own" else "server",
                enabled = enabled && bindingResult != null,
                onSelect = { source ->
                    if (!ready) {
                        message = "Сначала выберите профиль со ссылкой MRTT."
                    } else scope.launch {
                        val changed = withContext(Dispatchers.IO) {
                            runCatching { TurnBindings(context).selectSource(profileId, endpoint, source == "server") }.getOrDefault(false)
                        }
                        if (changed) {
                            message = ""
                            revision++
                        } else message = "Серверный доступ берётся из ссылки MRTT для текущего адреса. Импортируйте её во вкладке «Профили»."
                    }
                },
            )
            Text(when {
                bindingResult == null -> "Читаем параметры профиля…"
                bindingResult?.isFailure == true -> "Не удалось прочитать привязку. Импортируйте ссылку повторно."
                binding != null && !bindingMatches -> "Серверный доступ выдан на другой адрес или порт."
                binding == null -> "Свой аккаунт VK. Серверный доступ берётся из ссылки профиля."
                else -> "Используется ${binding.provider.uppercase()} из ссылки профиля."
            }, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            bindings?.grants.orEmpty().forEach { grant ->
                TextButton(enabled = enabled && bindingMatches && !checking, onClick = {
                    val id = profileId
                    scope.launch {
                        checking = true
                        try {
                            val profile = withContext(Dispatchers.IO) { profiles.getProfileOnce(id) }
                            val rtt = profile?.let { PingHelper.measurePing(context, it.copy(peer = endpoint), grant.provider) } ?: -1
                            message = if (rtt >= 0) "${grant.provider.uppercase()}: доступен ($rtt мс)."
                            else "${grant.provider.uppercase()}: проверка не прошла. Владелец может обновить привязку на сервере."
                        } finally { checking = false }
                    }
                }) { Text("Проверить и обновить ${grant.provider.uppercase()}") }
            }
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        }

        AnimatedVisibility(provider == "max", enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            AppSectionCard(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Привязка MAX", style = MaterialTheme.typography.titleMedium)
                Text("Аккаунт назначает владелец сервера.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { bindingDialog = "max" }, enabled = enabled && ready,
                    modifier = Modifier.fillMaxWidth(), shape = CircleShape) { Text("Серверная привязка MAX") }
            }
        }

        AppSectionCard(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            if (!ready) {
                TextButton(onClick = onOpenProfiles) { Text("Выберите профиль во вкладке «Профили»") }
            }
            if (provider == "vk") {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (binding != null) "Серверная привязка VK" else "Мой аккаунт VK", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium)
                    if (binding == null) {
                        TextButton(enabled = enabled && !loginBusy, onClick = {
                            if (vkSignedIn) {
                                VkAuthWebViewManager.clearVkAuthCookies()
                                vkSignedIn = false
                            } else {
                                scope.launch {
                                    loginBusy = true
                                    try {
                                        VkAuthWebViewManager.loginOnly(context).getOrThrow()
                                        vkSignedIn = true
                                        message = ""
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        message = "Не удалось завершить вход в VK."
                                    } finally { loginBusy = false }
                                }
                            }
                        }) { Text(if (loginBusy) "Вход…" else if (vkSignedIn) "Выйти" else "Вход") }
                    }
                }
                TextButton(enabled = enabled && ready, onClick = { bindingDialog = "vk" }) {
                    Text(if (binding != null) "Изменить привязку VK" else "Серверная привязка VK")
                }
                HorizontalDivider()
            }

            MrttChoice("Режим подключения", mode, connectionModes, enabled) { value ->
                scope.launch { store.saveConnectionMode(value) }
            }
            MrttChoice("Режим SRTP", if (direct || mode == SettingsStore.CONNECTION_MODE_RAWTUN) "wrap" else "dtls",
                listOf("dtls" to "DTLS-SRTP", "wrap" to "WRAP-SRTP"), enabled && mode != SettingsStore.CONNECTION_MODE_RAWTUN,
                indicator = if (direct || mode == SettingsStore.CONNECTION_MODE_RAWTUN) .5f else 1f,
                indicatorColor = Color(0xFF43A047)) {
                scope.launch { store.saveDirectMode(it == "wrap") }
            }
            MrttChoice("Транспорт TURN", turn, listOf("tcp" to "TCP", "udp" to "UDP"), enabled,
                indicator = if (turn == "tcp") .70f else 1f,
                indicatorColor = if (turn == "tcp") Color(0xFF43A047) else Color(0xFF8A9099)) { value ->
                scope.launch { store.saveTurnTransport(value) }
            }

            var power by remember(profileId, workers) { mutableFloatStateOf(workers.coerceIn(1, 100).toFloat()) }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Мощность", style = MaterialTheme.typography.titleMedium)
                Text((binding?.workers ?: power.roundToInt()).toString(), fontWeight = FontWeight.Bold)
            }
            WorkerSlider(value = binding?.workers?.toFloat() ?: power, onValueChange = { power = it },
                enabled = enabled && binding == null,
                onValueChangeFinished = {
                    val target = power.roundToInt()
                    val id = profileId
                    scope.launch {
                        profiles.saveProfileWorkers(id, target)
                        store.saveWorkerCount(id, target)
                    }
                })

            AnimatedVisibility(mode == SettingsStore.CONNECTION_MODE_SOCKS,
                enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                SocksOptions(store, enabled)
            }
        }

        AdvancedTransportOptions(store, enabled)
    }

    bindingDialog?.let { kind ->
        BindingDialog(profileId, endpoint, kind) {
            bindingDialog = null
            revision++
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkerSlider(value: Float, onValueChange: (Float) -> Unit, enabled: Boolean, onValueChangeFinished: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill = colors.onSurface.copy(alpha = if (enabled) 1f else .38f)
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = 1f..100f,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        thumb = {
            Box(Modifier.size(18.dp).background(fill, CircleShape).padding(2.dp)
                .background(colors.surfaceContainer, CircleShape))
        },
        track = { state ->
            Box(Modifier.fillMaxWidth().height(5.dp).drawBehind {
                val radius = CornerRadius(size.height / 2f)
                val fraction = ((state.value - 1f) / 99f).coerceIn(0f, 1f)
                val width = size.width * fraction
                drawRoundRect(colors.onSurface.copy(alpha = .14f), cornerRadius = radius)
                drawRoundRect(fill, topLeft = androidx.compose.ui.geometry.Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f, 0f),
                    size = Size(width, size.height), cornerRadius = radius)
            })
        },
    )
}

@Composable
private fun MrttChoice(
    title: String,
    selected: String,
    options: List<Pair<String, String>>,
    enabled: Boolean = true,
    indicator: Float? = null,
    indicatorColor: Color = Color.Unspecified,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Box(Modifier.widthIn(min = 90.dp, max = 135.dp)) {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled, shape = CircleShape,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                Column(Modifier.weight(1f).padding(start = 5.dp)) {
                    Text(options.firstOrNull { it.first == selected }?.second ?: selected,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
                    if (indicator != null) {
                        val progress = animateFloatAsState(indicator, label = "modeBar")
                        val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f)
                        Spacer(Modifier.padding(top = 2.dp).fillMaxWidth().height(4.dp).drawBehind {
                            val corners = CornerRadius(size.height / 2f)
                            drawRoundRect(track, cornerRadius = corners)
                            drawRoundRect(indicatorColor, size = Size(size.width * progress.value, size.height), cornerRadius = corners)
                        })
                    }
                }
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
                shape = MaterialTheme.shapes.small,
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 0.dp) {
                options.forEach { (value, label) ->
                    DropdownMenuItem(text = { Text(label, fontWeight = if (value == selected) FontWeight.Bold else FontWeight.Normal) },
                        onClick = { expanded = false; if (value != selected) onSelect(value) })
                }
            }
        }
    }
}

@Composable
private fun MrttToggle(title: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = value, enabled = enabled, onCheckedChange = onChange)
    }
}

@Composable
private fun SocksOptions(store: SettingsStore, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    val port by store.socksPort.collectAsStateWithLifecycle(initialValue = 1080)
    val auth by store.socksAuthEnabled.collectAsStateWithLifecycle(initialValue = false)
    val username by store.socksUsername.collectAsStateWithLifecycle(initialValue = "")
    val password by store.socksPassword.collectAsStateWithLifecycle(initialValue = "")
    var edit by remember { mutableStateOf(false) }
    Column {
        HorizontalDivider()
        TextButton(onClick = { edit = true }, enabled = enabled) { Text("SOCKS5 · 127.0.0.1:$port") }
        MrttToggle("Авторизация SOCKS5", auth, enabled) {
            scope.launch { store.saveSocksAuthEnabled(it) }
            if (it) edit = true
        }
    }
    if (edit) {
        var newPort by remember(port) { mutableStateOf(port.toString()) }
        var user by remember(username) { mutableStateOf(username) }
        var secret by remember(password) { mutableStateOf(password) }
        AlertDialog(onDismissRequest = { edit = false }, title = { Text("SOCKS5") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsField(newPort, { newPort = it.filter(Char::isDigit).take(5) }, "Локальный порт")
                if (auth) {
                    SettingsField(user, { user = it }, "Логин")
                    SettingsField(secret, { secret = it }, "Пароль", secret = true)
                }
            }
        }, confirmButton = {
            val parsed = newPort.toIntOrNull()
            TextButton(enabled = parsed != null && parsed in 1..65535 &&
                (!auth || user.isNotBlank() && secret.isNotBlank() && user.toByteArray().size <= 255 && secret.toByteArray().size <= 255),
                onClick = {
                    scope.launch {
                        store.saveSocksPort(requireNotNull(parsed))
                        if (auth) {
                            store.saveSocksUsername(user)
                            store.saveSocksPassword(secret)
                        }
                    }
                    edit = false
                }) { Text("Сохранить") }
        }, dismissButton = { TextButton(onClick = { edit = false }) { Text("Отмена") } })
    }
}

@Composable
private fun AdvancedTransportOptions(store: SettingsStore, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Text(if (expanded) "Скрыть дополнительные настройки" else "Дополнительные настройки")
    }
    AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val obfs by store.obfsMode.collectAsStateWithLifecycle(initialValue = "audio")
        val dns by store.goDnsPreset.collectAsStateWithLifecycle(initialValue = "yandex")
        val custom by store.goDnsCustom.collectAsStateWithLifecycle(initialValue = "")
        val doh by store.goDnsDohCustom.collectAsStateWithLifecycle(initialValue = "")
        val manual by store.manualPortsEnabled.collectAsStateWithLifecycle(initialValue = false)
        val dtls by store.serverDtlsPort.collectAsStateWithLifecycle(initialValue = 56000)
        val wg by store.serverWgPort.collectAsStateWithLifecycle(initialValue = 56001)
        val direct by store.serverDirectPort.collectAsStateWithLifecycle(initialValue = 56002)
        val raw by store.serverRawPort.collectAsStateWithLifecycle(initialValue = 56003)
        val local by store.listenPort.collectAsStateWithLifecycle(initialValue = 9000)
        var dnsEditor by remember { mutableStateOf<String?>(null) }
        var portsEditor by remember { mutableStateOf(false) }
        AppSectionCard(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            MrttChoice("Тип медиапотока", obfs, listOf("audio" to "Аудио", "video" to "Видео"), enabled) {
                scope.launch { store.saveObfsMode(it) }
            }
            MrttChoice("DNS", dns, listOf("yandex" to "Яндекс", "cloudflare" to "Cloudflare", "google" to "Google",
                "operator" to "Оператор", "custom" to "Свой DNS", "doh-custom" to "Свой DoH"), enabled) {
                if (it == "custom" || it == "doh-custom") dnsEditor = it
                else scope.launch { store.saveGoDns(it) }
            }
            if (dns == "custom" || dns == "doh-custom") TextButton(enabled = enabled, onClick = { dnsEditor = dns }) {
                Text("Изменить адрес DNS")
            }
            MrttToggle("Порты вручную", manual, enabled) { scope.launch { store.saveManualPortsEnabled(it) } }
            if (manual) TextButton(enabled = enabled, onClick = { portsEditor = true }) { Text("Настроить порты") }
        }
        dnsEditor?.let { kind ->
            var input by remember(kind) { mutableStateOf(if (kind == "custom") custom else doh) }
            val valid = if (kind == "custom") SettingsStore.normalizeGoDnsServers(input).isNotBlank()
                else runCatching { java.net.URI(input.trim()).let { it.scheme == "https" && it.host != null && it.userInfo == null } }.getOrDefault(false)
            AlertDialog(onDismissRequest = { dnsEditor = null }, title = { Text("Адрес DNS") },
                text = { SettingsField(input, { input = it }, if (kind == "custom") "IP-адрес" else "HTTPS URL") },
                confirmButton = { TextButton(enabled = valid, onClick = {
                    scope.launch { store.saveGoDns(kind, custom = input.trim().takeIf { kind == "custom" },
                        dohCustom = input.trim().takeIf { kind == "doh-custom" }) }
                    dnsEditor = null
                }) { Text("Сохранить") } },
                dismissButton = { TextButton(onClick = { dnsEditor = null }) { Text("Отмена") } })
        }
        if (portsEditor) {
            val labels = listOf("DTLS", "WireGuard", "WRAP-SRTP", "Raw IP", "Локальный порт")
            val ports = remember { mutableStateListOf(dtls.toString(), wg.toString(), direct.toString(), raw.toString(), local.toString()) }
            AlertDialog(onDismissRequest = { portsEditor = false }, title = { Text("Порты") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    labels.forEachIndexed { index, label -> SettingsField(ports[index], { ports[index] = it.filter(Char::isDigit).take(5) }, label) }
                }
            }, confirmButton = {
                val parsed = ports.map { it.toIntOrNull() ?: 0 }
                TextButton(enabled = parsed.all { it in 1..65535 }, onClick = {
                    scope.launch { store.saveTransportPorts(parsed[0], parsed[1], parsed[2], parsed[3], parsed[4]) }
                    portsEditor = false
                }) { Text("Сохранить") }
            }, dismissButton = { TextButton(onClick = { portsEditor = false }) { Text("Отмена") } })
        }
    }
}

@Composable
internal fun MrttQuickSettings(store: SettingsStore, themeMode: String, onThemeChange: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wifi by store.stopOnWifi.collectAsStateWithLifecycle(initialValue = false)
    val logs by store.detailedLogs.collectAsStateWithLifecycle(initialValue = false)
    val switchLogs by store.autoSwitchToLogs.collectAsStateWithLifecycle(initialValue = true)
    val pipeline by store.connectionPipelineEnabled.collectAsStateWithLifecycle(initialValue = true)
    val palette by store.themePalette.collectAsStateWithLifecycle(initialValue = "mrtt")
    val dynamic by store.isDynamicColor.collectAsStateWithLifecycle(initialValue = false)
    val role by store.interfaceRole.collectAsStateWithLifecycle(initialValue = "admin")
    MrttDialog(onDismissRequest = onClose, title = { Text("Настройки", fontWeight = FontWeight.Bold) }, text = {
        Column {
            MrttChoice("Оформление", themeMode, listOf("system" to "Системное", "light" to "Светлое", "dark" to "Тёмное"), onSelect = onThemeChange)
            MrttChoice("Палитра", palette, listOf("mrtt" to "MRTT", "indigo" to "Индиго", "forest" to "Лес", "espresso" to "Эспрессо")) {
                scope.launch { store.saveThemePalette(it) }
            }
            MrttToggle("Системные цвета", dynamic) { scope.launch { store.saveDynamicColor(it) } }
            MrttToggle("Автопауза при Wi-Fi", wifi) { scope.launch { store.saveStopOnWifi(it) } }
            MrttToggle("Подробные логи", logs) { scope.launch { store.saveDetailedLogs(it) } }
            MrttToggle("Открывать логи при подключении", switchLogs) { scope.launch { store.saveAutoSwitchToLogs(it) } }
            MrttToggle("Этапы подключения", pipeline) { scope.launch { store.saveConnectionPipelineEnabled(it) } }
            MrttChoice("Интерфейс", role, listOf("admin" to "Владелец", "user" to "Участник")) {
                scope.launch { store.saveInterfaceRole(it) }
            }
            HorizontalDivider()
            TextButton(onClick = { openMRTTPage(context, "https://github.com/ttrroyy/MRTT/releases") }) { Text("Обновления MRTT") }
            TextButton(onClick = { openMRTTPage(context, "https://github.com/ttrroyy/MRTT") }) { Text("Проект на GitHub") }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Готово") } })
}

@Composable
private fun SettingsField(value: String, onValueChange: (String) -> Unit, label: String, secret: Boolean = false) {
    OutlinedTextField(value, onValueChange, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
}

private fun openMRTTPage(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
