package com.wdtt.client.ui

import androidx.compose.ui.graphics.Color

import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.ManagedServer
import com.wdtt.client.ServersStore
import kotlinx.coroutines.launch

private sealed class ServersTabScreen {
    object ServerList : ServersTabScreen()
    data class ServerOverview(val serverId: String) : ServersTabScreen()
    data class AccessList(val serverId: String) : ServersTabScreen()
}

@Composable
fun ServersTab() {
    val context = LocalContext.current
    val serversStore = remember { ServersStore(context) }

    var screen by rememberSaveable(stateSaver = ServersTabScreenSaver) {
        mutableStateOf<ServersTabScreen>(ServersTabScreen.ServerList)
    }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    // На экранах конкретного сервера системный жест «Назад» должен вернуться
    // к списку серверов, а не закрыть Activity.
    BackHandler(enabled = screen !is ServersTabScreen.ServerList) {
        screen = when (val current = screen) {
            is ServersTabScreen.AccessList -> ServersTabScreen.ServerOverview(current.serverId)
            is ServersTabScreen.ServerOverview -> ServersTabScreen.ServerList
            is ServersTabScreen.ServerList -> ServersTabScreen.ServerList
        }
    }

    val screenStateHolder = rememberSaveableStateHolder()
    val screenKey = when (val current = screen) {
        ServersTabScreen.ServerList -> "list"
        is ServersTabScreen.ServerOverview -> "overview:${current.serverId}"
        is ServersTabScreen.AccessList -> "access:${current.serverId}"
    }
    screenStateHolder.SaveableStateProvider(screenKey) {
        when (val s = screen) {
            is ServersTabScreen.ServerList -> ServerListScreen(
                serversStore = serversStore,
                onOpenServer = { id -> screen = ServersTabScreen.ServerOverview(id) },
                onAddServer = { editing = "" },
            )
            is ServersTabScreen.ServerOverview -> ServerOverviewHost(
                serversStore = serversStore,
                serverId = s.serverId,
                onOpenAccess = { screen = ServersTabScreen.AccessList(s.serverId) },
                onOpenDeploy = { editing = s.serverId },
                onBack = { screen = ServersTabScreen.ServerList },
            )
            is ServersTabScreen.AccessList -> AccessListHost(
                serversStore = serversStore,
                serverId = s.serverId,
                onBack = { screen = ServersTabScreen.ServerOverview(s.serverId) },
            )
        }
    }
    editing?.let { id ->
        ServerForm(id.ifEmpty { null }, onSave = { savedId ->
            editing = null
            screen = ServersTabScreen.ServerOverview(savedId)
        }, onClose = { editing = null })
    }
}

/**
 * Простой saver для sealed-состояния навигации: сериализуем в пару
 * (тип, id-или-null) строками — тот же подход, что и остальной rememberSaveable
 * в этом файле, без внешних зависимостей вроде kotlinx.serialization.
 */
private val ServersTabScreenSaver = androidx.compose.runtime.saveable.Saver<ServersTabScreen, List<String>>(
    save = { state ->
        when (state) {
            is ServersTabScreen.ServerList -> listOf("list")
            is ServersTabScreen.ServerOverview -> listOf("overview", state.serverId)
            is ServersTabScreen.AccessList -> listOf("access", state.serverId)
        }
    },
    restore = { saved ->
        when (saved.getOrNull(0)) {
            "overview" -> ServersTabScreen.ServerOverview(saved.getOrElse(1) { "" })
            "access" -> ServersTabScreen.AccessList(saved.getOrElse(1) { "" })
            "deploy" -> saved.getOrNull(1)?.takeIf(String::isNotBlank)?.let { ServersTabScreen.ServerOverview(it) }
                ?: ServersTabScreen.ServerList
            else -> ServersTabScreen.ServerList
        }
    }
)

/**
 * Ждём появления сервера с нужным id в потоке ServersStore.servers (после
 * навигации из ServerList он гарантированно там уже есть) и передаём его в
 * AccessListScreen. Если сервер вдруг исчез (удалили в другом месте) —
 * откатываемся на список.
 */
@Composable
private fun AccessListHost(
    serversStore: ServersStore,
    serverId: String,
    onBack: () -> Unit,
) {
    val servers by serversStore.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    val server = servers.find { it.id == serverId }
    LaunchedEffect(servers, serverId) {
        if (servers.isNotEmpty() && server == null) {
            onBack()
        }
    }

    if (server != null) {
        AccessListScreen(server = server, onBack = onBack)
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    }
}

@Composable
private fun ServerOverviewHost(
    serversStore: ServersStore,
    serverId: String,
    onOpenAccess: () -> Unit,
    onOpenDeploy: () -> Unit,
    onBack: () -> Unit,
) {
    val servers by serversStore.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    val server = servers.find { it.id == serverId }
    val scope = rememberCoroutineScope()
    var showActions by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showMaxOwner by remember { mutableStateOf(false) }
    var showVkOwner by remember { mutableStateOf(false) }
    var showShare by remember { mutableStateOf(false) }
    var showCascade by remember { mutableStateOf(false) }
    var showInstall by remember { mutableStateOf(false) }
    var showUninstall by remember { mutableStateOf(false) }

    LaunchedEffect(servers, serverId) {
        if (servers.isNotEmpty() && server == null) onBack()
    }

    if (server == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    } else {
        ServerOverviewScreen(
            server = server,
            onOpenAccess = onOpenAccess,
            onOpenDeploy = onOpenDeploy,
            onInstall = { showInstall = true },
            onUninstall = { showUninstall = true },
            onBack = onBack,
            showActions = showActions,
            onShowActions = { showActions = it },
            onRename = { showRename = true },
            onBindMax = { showMaxOwner = true },
            onBindVk = { showVkOwner = true },
            onShare = { showShare = true },
            onCascade = { showCascade = true },
            onDelete = { showDeleteConfirm = true },
        )
        if (showMaxOwner) MaxOwnerDialog(server) { showMaxOwner = false }
        if (showVkOwner) VkOwnerDialog(server) { showVkOwner = false }
        if (showShare) ShareProviderDialog(server) { showShare = false }
        if (showCascade) ServerCascadeDialog(server, servers) { showCascade = false }
        if (showInstall) ServerInstallDialog(server) { showInstall = false }
        if (showUninstall) ServerInstallDialog(server, uninstall = true) { showUninstall = false }
        if (showRename) {
            SaveServerNameDialog(
                initialName = server.name.ifBlank { server.ip },
                onDismiss = { showRename = false },
                onConfirm = { name ->
                    scope.launch { serversStore.updateServer(server.copy(name = name)) }
                    showRename = false
                }
            )
        }
        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text("Удалить сервер?") },
                text = { Text("Из приложения будут удалены только данные подключения. Сервер и созданные на нём доступы останутся без изменений.") },
                confirmButton = {
                    Button(
                        onClick = {
                            scope.launch { serversStore.deleteServer(server.id) }
                            showDeleteConfirm = false
                            onBack()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) { Text("Удалить") }
                },
                dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Отмена") } },
            )
        }
    }
}

@Composable
private fun ServerOverviewScreen(
    server: ManagedServer,
    onOpenAccess: () -> Unit,
    onOpenDeploy: () -> Unit,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    onBack: () -> Unit,
    showActions: Boolean,
    onShowActions: (Boolean) -> Unit,
    onRename: () -> Unit,
    onBindMax: () -> Unit,
    onBindVk: () -> Unit,
    onShare: () -> Unit,
    onCascade: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад к серверам",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    server.ip,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { onShowActions(true) }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Действия с сервером",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = showActions,
                    onDismissRequest = { onShowActions(false) },
                    modifier = Modifier.width(216.dp).padding(vertical = 4.dp),
                    shape = RoundedCornerShape(22.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    tonalElevation = 2.dp,
                    shadowElevation = 6.dp,
                ) {
                    DropdownMenuItem(text = { Text("Изменить доступ") }, onClick = {
                        onShowActions(false)
                        onOpenDeploy()
                    })
                    DropdownMenuItem(text = { Text("Установить / обновить MRTT") }, onClick = {
                        onShowActions(false)
                        onInstall()
                    })
                    DropdownMenuItem(text = { Text("Удалить MRTT с сервера") }, onClick = {
                        onShowActions(false)
                        onUninstall()
                    })
                    DropdownMenuItem(text = { Text("Привязать MAX") }, onClick = {
                        onShowActions(false)
                        onBindMax()
                    })
                    DropdownMenuItem(text = { Text("Привязать VK") }, onClick = {
                        onShowActions(false)
                        onBindVk()
                    })
                    DropdownMenuItem(text = { Text("Раздать доступ") }, onClick = {
                        onShowActions(false)
                        onShare()
                    })
                    DropdownMenuItem(text = { Text("Каскад") }, onClick = {
                        onShowActions(false)
                        onCascade()
                    })
                    DropdownMenuItem(
                        modifier = Modifier.heightIn(min = 54.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        text = { Text("Переименовать", fontWeight = FontWeight.Medium) },
                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        onClick = {
                            onShowActions(false)
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        modifier = Modifier.heightIn(min = 54.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium) },
                        leadingIcon = {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        },
                        onClick = {
                            onShowActions(false)
                            onDelete()
                        },
                    )
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                AppSectionCard(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Icon(
                                Icons.Filled.Dns,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(10.dp).size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(server.ip, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "SSH ${server.sshPort}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (server.manualPortsEnabled) {
                        Text(
                            "UDP ${server.dtlsPort}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Text(
                    "Действия",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                )
            }
            item {
                ServerActionCard(
                    icon = Icons.Filled.People,
                    title = "Пользователи и подписки",
                    description = "Доступы, лимиты устройств и сроки действия",
                    onClick = onOpenAccess,
                )
            }
            item {
                ServerActionCard(
                    icon = Icons.Filled.Settings,
                    title = "Установить / обновить MRTT",
                    description = "Установка на VPS через SSH",
                    onClick = onInstall,
                )
            }
        }
    }
}

@Composable
private fun ServerActionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    AppSectionCard(
        modifier = Modifier.clickable(onClick = onClick),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        shape = RoundedCornerShape(24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp).size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerListScreen(
    serversStore: ServersStore,
    onOpenServer: (String) -> Unit,
    onAddServer: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { serversStore.migrateLegacyServerIfNeeded() }
    val servers by serversStore.servers.collectAsStateWithLifecycle(initialValue = emptyList())

    var multiSelectMode by rememberSaveable { mutableStateOf(false) }
    var selectedForDeploy by rememberSaveable { mutableStateOf<Set<String>>(emptySet()) }
    var showMultiDeployConfirm by remember { mutableStateOf(false) }

    fun exitMultiSelect() {
        multiSelectMode = false
        selectedForDeploy = emptySet()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (multiSelectMode) "Выберите серверы" else "Серверы",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (multiSelectMode) "Выбрано: ${selectedForDeploy.size}" else "VPS, на которые вы ставите MRTT. Установка и настройка подключения выполняются по SSH.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (multiSelectMode) {
                    TextButton(onClick = ::exitMultiSelect) {
                        Text("Отмена")
                    }
                }
            }

            if (servers.size > 1 && !multiSelectMode) {
                OutlinedButton(
                    onClick = { multiSelectMode = true },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Обновить несколько серверов", fontWeight = FontWeight.SemiBold)
                }
            }

            if (servers.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppSectionCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Filled.Dns, contentDescription = null, modifier = Modifier.size(24.dp))
                            Text("Серверов пока нет", fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            "1. Добавьте VPS: адрес, SSH-логин и пароль или ключ.\n" +
                                "2. Откройте сервер и установите MRTT.\n" +
                                "3. Создайте профили и поделитесь ими ссылкой или QR-кодом.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    AddServerButton(onAddServer)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 4.dp,
                        bottom = 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(servers, key = { it.id }) { server ->
                        if (multiSelectMode) {
                            ServerCard(
                                server = server,
                                multiSelectMode = true,
                                isChecked = selectedForDeploy.contains(server.id),
                                onCheckedChange = { checked ->
                                    selectedForDeploy = if (checked) selectedForDeploy + server.id else selectedForDeploy - server.id
                                },
                                onOpenServer = { onOpenServer(server.id) },
                            )
                        } else {
                            ServerCard(
                                server = server,
                                multiSelectMode = false,
                                isChecked = false,
                                onCheckedChange = {},
                                onOpenServer = { onOpenServer(server.id) },
                            )
                        }
                    }
                    if (!multiSelectMode) item(key = "add-server") { AddServerButton(onAddServer) }
                }
            }

            if (multiSelectMode && selectedForDeploy.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Button(
                        onClick = { showMultiDeployConfirm = true },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(contentColor = MaterialTheme.colorScheme.onPrimary),
                    ) {
                        Text("Установить на выбранные (${selectedForDeploy.size})", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

    }

    if (showMultiDeployConfirm) {
        val targets = servers.filter { selectedForDeploy.contains(it.id) }
        MultiDeployConfirmDialog(
            servers = targets,
            onDismiss = { showMultiDeployConfirm = false },
            onConfirm = {
                showMultiDeployConfirm = false
                if (DeploymentQueue.start(context, targets)) exitMultiSelect()
                else android.widget.Toast.makeText(context, "Установка уже выполняется", android.widget.Toast.LENGTH_SHORT).show()
            }
        )
    }


}

@Composable
private fun AddServerButton(onClick: () -> Unit) {
    val shape = RoundedCornerShape(percent = 50)
    Surface(onClick = onClick, color = Color.Transparent, shape = shape, contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().height(52.dp).mrttGlass(shape)) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text("Добавить сервер", modifier = Modifier.padding(start = 8.dp))
        }
    }
}
@Composable
private fun ServerCard(
    server: ManagedServer,
    multiSelectMode: Boolean,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onOpenServer: () -> Unit,
) {
    AppSectionCard(
        modifier = Modifier.clickable {
            if (multiSelectMode) onCheckedChange(!isChecked) else onOpenServer()
        },
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 15.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (multiSelectMode) {
                Checkbox(checked = isChecked, onCheckedChange = onCheckedChange)
                Spacer(modifier = Modifier.width(8.dp))
            } else {
                Icon(Icons.Filled.Dns, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    server.name.ifBlank { server.ip },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${server.ip} · SSH ${server.sshPort} · UDP ${server.dtlsPort}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
