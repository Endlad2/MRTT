package com.wdtt.client.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun SettingsTab(store: SettingsStore, state: SettingsStore.TransportScreenState) {
    val context = LocalContext.current
    val profiles = remember(context) { ProfilesStore(context) }
    val scope = rememberCoroutineScope()
    val (profileId, endpoint, srtp, turn, workers) = state
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val starting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val reconnecting by TunnelManager.isReconnecting.collectAsStateWithLifecycle()
    val enabled = !running && !starting && !reconnecting
    val ready = profileId.isNotBlank() && endpoint.isNotBlank()
    var revision by remember { mutableIntStateOf(0) }
    val bindingResult by key(profileId, endpoint) {
        produceState<Result<ProfileTurnBindings?>?>(null, revision) {
            value = withContext(Dispatchers.IO) { runCatching { TurnBindings(context).storedOptions(profileId, endpoint) } }
        }
    }
    val bindings = bindingResult?.getOrNull()
    val providerFlow = remember(store, profileId) { store.transportProvider(profileId) }
    val preferredProvider by providerFlow.collectAsStateWithLifecycle(initialValue = null)
    val provider = preferredProvider ?: bindings?.selected ?: "vk"
    val serverSelected = bindings?.serverSelected == true
    val binding = bindings?.takeIf { it.serverSelected }?.grants?.firstOrNull { it.provider == provider }
    val bindingMatches = bindings?.active?.peer == endpoint
    var message by remember { mutableStateOf("") }
    var loginBusy by remember { mutableStateOf(false) }
    var checking by remember(profileId, endpoint) { mutableStateOf(false) }
    var vkSignedIn by remember { mutableStateOf(false) }
    var maxServer by remember(profileId, endpoint) { mutableStateOf<ManagedServer?>(null) }
    val ownMax by produceState<TurnBindingConfig?>(null, profileId, endpoint, revision) {
        value = withContext(Dispatchers.IO) { runCatching { TurnBindings(context).ownMax(profileId, endpoint) }.getOrNull() }
    }
    LaunchedEffect(Unit) {
        vkSignedIn = withContext(Dispatchers.IO) { VkAuthWebViewManager.hasVkSessionCookie() }
    }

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
                            if (provider != id) scope.launch {
                                store.saveTransportProvider(profileId, id)
                                message = ""
                            }
                        },
                    )
                }
            }
            ConnectionModeSwitch(
                options = listOf(ConnectionModeOption("own", "Свой аккаунт"), ConnectionModeOption("server", "Серверная привязка")),
                selected = if (serverSelected) "server" else "own",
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
            val warning = when {
                bindingResult?.isFailure == true -> "Не удалось прочитать привязку. Импортируйте ссылку повторно."
                serverSelected && !bindingMatches -> "Серверный доступ выдан на другой адрес или порт."
                binding == null && serverSelected -> "В ссылке нет привязки ${provider.uppercase()}."
                else -> null
            }
            warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (binding != null) {
                TextButton(enabled = enabled && bindingMatches && !checking, onClick = {
                    val id = profileId
                    scope.launch {
                        checking = true
                        try {
                            val profile = withContext(Dispatchers.IO) { profiles.getProfileOnce(id) }
                            val rtt = profile?.let { PingHelper.measurePing(context, it.copy(peer = endpoint), binding.provider) } ?: -1
                            message = if (rtt >= 0) "Доступен ($rtt мс)." else "Привязка недоступна."
                        } finally { checking = false }
                    }
                }) { Text("Проверить привязку") }
            }
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        }

        if (provider == "max" && !serverSelected) {
            AppSectionCard(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("MAX", style = MaterialTheme.typography.titleMedium)
                Text(if (ownMax != null) "MAX привязан" else "Войдите в MAX и откройте нужную группу.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(enabled = enabled, onClick = {
                    scope.launch {
                        if (!ready) {
                            message = "Сначала выберите профиль вашего сервера."
                        } else {
                            val owner = ServersStore(context).servers.first().firstOrNull {
                                PeerAddress.host(it.ip).equals(PeerAddress.host(endpoint), true) && it.adminCertPin.isNotBlank()
                            }
                            if (owner == null) message = "Для своего аккаунта MAX добавьте и установите этот VPS во вкладке «Серверы»."
                            else maxServer = owner
                        }
                    }
                }, modifier = Modifier.fillMaxWidth(), shape = CircleShape) {
                    Text(if (ownMax == null) "Привязать MAX" else "Изменить привязку")
                }
            }
        }
        if (provider == "vk" && !serverSelected) {
            AppSectionCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Мой аккаунт VK", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(enabled = enabled && !loginBusy, onClick = {
                        if (vkSignedIn) {
                            VkAuthWebViewManager.clearVkAuthCookies()
                            vkSignedIn = false
                        } else scope.launch {
                            loginBusy = true
                            try {
                                VkAuthWebViewManager.loginOnly(context).getOrThrow()
                                vkSignedIn = true
                                message = ""
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { message = "Не удалось завершить вход в VK." }
                            finally { loginBusy = false }
                        }
                    }) { Text(if (loginBusy) "Вход…" else if (vkSignedIn) "Выйти" else "Вход") }
                }
            }
        }

        AppSectionCard(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            MrttChoice("Режим SRTP", srtp,
                listOf("wrap" to "WRAP-SRTP", "dtls" to "DTLS-SRTP", "auto" to "Авто"), enabled,
                indicator = if (srtp == "wrap") .5f else 1f,
                indicatorColor = if (srtp == "auto") Color(0xFF8A9099) else Color(0xFF43A047)) {
                scope.launch { store.saveNativeSrtpMode(it) }
            }
            MrttChoice("Транспорт TURN", turn, listOf("tcp" to "TCP", "udp" to "UDP"), enabled,
                indicator = if (turn == "tcp") .70f else 1f,
                indicatorColor = if (turn == "tcp") Color(0xFF43A047) else Color(0xFF8A9099)) { value ->
                scope.launch { store.saveTurnTransport(value) }
            }

            TransportNetworkOptions(store, enabled)
            key(profileId) {
                val grant = binding ?: ownMax?.takeIf { provider == "max" && !serverSelected }
                WorkerControls(workers, grant?.workers ?: SettingsStore.VK_ACCOUNT_MAX_WORKERS, enabled) { target ->
                    val id = profileId
                    scope.launch {
                        profiles.saveProfileWorkers(id, target)
                        store.saveWorkerCount(id, target)
                    }
                }
            }

        }

    }

    maxServer?.let { server ->
        MaxOwnerDialog(server, existingId = "max-${profileId.take(48)}", onSaved = { account ->
            val profile = requireNotNull(profiles.getProfileOnce(profileId))
            bindOwnedMaxProfile(context, server, profile, endpoint, account)
            revision++
        }, onClose = { maxServer = null })
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkerControls(workers: Int, limit: Int, enabled: Boolean, onCommit: (Int) -> Unit) {
    var power by remember(workers, limit) { mutableFloatStateOf(workers.coerceIn(1, limit).toFloat()) }
    val rounded by remember { derivedStateOf { power.roundToInt() } }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Мощность", style = MaterialTheme.typography.titleMedium)
        Text(rounded.toString(), fontWeight = FontWeight.Bold)
    }
    val colors = MaterialTheme.colorScheme
    val fill = colors.onSurface.copy(alpha = if (enabled) 1f else .38f)
    Slider(
        value = power,
        onValueChange = { power = it },
        onValueChangeFinished = { if (rounded != workers) onCommit(rounded) },
        valueRange = 1f..maxOf(2, limit).toFloat(),
        enabled = enabled && limit > 1,
        modifier = Modifier.fillMaxWidth(),
        thumb = {
            Box(Modifier.size(18.dp).background(fill, CircleShape).padding(2.dp)
                .background(colors.surfaceContainer, CircleShape))
        },
        track = { state ->
            Box(Modifier.fillMaxWidth().height(5.dp).drawBehind {
                val radius = CornerRadius(size.height / 2f)
                val fraction = if (limit == 1) 1f else ((state.value - 1f) / (limit - 1)).coerceIn(0f, 1f)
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
private fun TransportNetworkOptions(store: SettingsStore, enabled: Boolean) {
    val scope = rememberCoroutineScope()
        val obfs by store.obfsMode.collectAsStateWithLifecycle(initialValue = "audio")
        val dns by store.goDnsPreset.collectAsStateWithLifecycle(initialValue = "yandex")
        val custom by store.goDnsCustom.collectAsStateWithLifecycle(initialValue = "")
        val doh by store.goDnsDohCustom.collectAsStateWithLifecycle(initialValue = "")
        var dnsEditor by remember { mutableStateOf<String?>(null) }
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
