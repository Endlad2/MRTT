package com.wdtt.client.ui

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.wdtt.client.ManagedServer
import com.wdtt.client.PersonalMax
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

private const val MAX_WEB = "https://web.max.ru"
private val groupIdPattern = Regex("-?[0-9]{1,63}")
private val accountIdPattern = Regex("[A-Za-z0-9_-]{1,64}")

@Composable
internal fun MaxOwnerDialog(server: ManagedServer? = null, existingId: String? = null,
    onSaved: suspend (String) -> Unit = {}, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf(existingId ?: "max-owner") }
    var opened by remember { mutableStateOf(server == null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var view by remember { mutableStateOf<WebView?>(null) }
    val owner = LocalLifecycleOwner.current
    var status by remember { mutableStateOf("Ожидание входа. Войдите в свой аккаунт MAX.") }
    var failure by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var pageReady by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val currentOnSaved by rememberUpdatedState(onSaved)
    LaunchedEffect(view, retry) {
        val browser = view ?: return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (!saved && !failure) {
                val response = kotlinx.coroutines.withTimeoutOrNull(4000) { suspendCancellableCoroutine<String?> { waiter ->
                    browser.evaluateJavascript(readMAXSession) { if (waiter.isActive) waiter.resume(it) }
                } }
                val session = runCatching { JSONObject(response.orEmpty()) }.getOrNull()
                if (session != null) {
                    val token = session.optString("token")
                    val device = session.optString("device")
                    val group = maxGroupFromUrl(session.optString("url"))
                    if (token.length in 32..8192 && token.none(Char::isWhitespace)) {
                        status = "Вход выполнен. Создайте группу в MAX или откройте существующую."
                        if (group != null && device.length in 4..128 && device.none(Char::isWhitespace)) {
                            busy = true
                            status = "Группа найдена — сохраняем привязку…"
                            val agent = JSONObject().put("deviceType", "WEB").put("pushDeviceType", "WEBPUSH")
                                .put("appVersion", "26.10.3").put("deviceName", "Android WebView")
                                .put("osVersion", android.os.Build.VERSION.RELEASE)
                            for ((key, field) in listOf("headerUserAgent" to "agent", "locale" to "locale",
                                "deviceLocale" to "locale", "screen" to "screen", "timezone" to "zone")) {
                                agent.put(key, session.optString(field))
                            }
                            val body = JSONObject().put("transport", "web").put("group_id", group)
                                .put("token", token).put("device_id", device).put("user_agent", agent).toString().toByteArray()
                            try {
                                withContext(Dispatchers.IO) {
                                    if (server == null) PersonalMax(context).bind(JSONObject(body.toString(Charsets.UTF_8)))
                                    else ManagedServerSSH.connect(context, server).use { it.runRoot(providerImportCommand(account), body) }
                                }
                                currentOnSaved(account)
                                saved = true
                                status = "Токен и группа привязаны. MAX готов к подключению."
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) {
                                failure = true
                                status = if (server == null) "Не удалось сохранить привязку MAX на телефоне."
                                    else "Не удалось сохранить привязку. Проверьте SSH и обновите сервер MRTT."
                            } finally {
                                body.fill(0)
                                busy = false
                            }
                        }
                    }
                }
                if (!saved && !failure) delay(1500)
            }
        }
    }
    if (opened) {
        Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                Column(Modifier.fillMaxSize().imePadding()) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Привязка MAX", style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = onClose, enabled = !busy) { Icon(Icons.Filled.Close, "Закрыть") }
                    }
                    Text(status, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = if (failure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        AndroidView(factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = !allowedMAXPage(r.url)
                                    override fun onPageFinished(v: WebView, url: String) { pageReady = true }
                                }
                                view = this
                                loadUrl(MAX_WEB)
                            }
                        }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.stopLoading(); it.destroy(); view = null })
                        if ((!pageReady && !failure) || busy) CircularProgressIndicator()
                    }
                    if (failure) TextButton(onClick = { failure = false; retry++ }) { Text("Повторить") }
                    if (saved) Button(onClick = onClose, modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("Готово") }
                }
            }
        }
        return
    }
    MrttDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Привязка MAX") },
        text = {
            Column {
                if (!opened) {
                    if (existingId == null) OutlinedTextField(account, { account = it.take(64) },
                        label = { Text("ID аккаунта на VPS") }, singleLine = true, shape = MaterialTheme.shapes.small)
                    Text("Войдите в свой аккаунт. Сессия будет сохранена на VPS по SSH. При первой настройке служба MRTT перезапустится.")
                }
                if (message.isNotEmpty()) Text(message)
            }
        },
        confirmButton = {
            TextButton(
                enabled = accountIdPattern.matches(account), onClick = { opened = true },
            ) { Text("Открыть MAX") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Закрыть") } },
    )
}

private fun allowedMAXPage(uri: Uri): Boolean = uri.scheme == "https" && uri.userInfo == null &&
    uri.port in listOf(-1, 443) && uri.host in listOf("web.max.ru", "id.vk.com", "id.vk.ru")

private fun maxGroupFromUrl(url: String): String? {
    val uri = Uri.parse(url)
    if (!allowedMAXPage(uri) || uri.host != "web.max.ru") return null
    val segments = uri.pathSegments
    val path = if (segments.firstOrNull() in listOf("chat", "chats", "c")) segments.getOrNull(1) else segments.firstOrNull()
    return (listOf(path) + listOf("chat_id", "chatId", "chat", "chat_id_str").map { uri.getQueryParameter(it) })
        .firstOrNull { it != null && groupIdPattern.matches(it) }
}

internal fun providerImportCommand(id: String): String = """
    set -eu
    umask 077
    test -x /usr/local/bin/wdtt-server
    systemctl is-active --quiet wdtt
    exec 9>/run/lock/mrtt-max-owner
    flock -x 9
    restart=0
    test -f /etc/wdtt/turn-bindings.json && test -d /etc/wdtt/max-accounts || restart=1
    install -d -m 0700 /etc/wdtt/max-accounts
    if [ ! -e /etc/wdtt/max.key ]; then
        key=${'$'}(mktemp /etc/wdtt/.max-key.XXXXXXXX)
        trap 'rm -f -- "${'$'}key"' EXIT
        openssl rand -base64 32 > "${'$'}key"
        mv -T -- "${'$'}key" /etc/wdtt/max.key
    fi
    /usr/local/bin/wdtt-server --provider-accounts-dir /etc/wdtt/max-accounts \
        --provider-key-file /etc/wdtt/max.key --provider-import '$id'
    if [ ! -e /etc/wdtt/turn-bindings.json ]; then
        registry=${'$'}(mktemp /etc/wdtt/.bindings.XXXXXXXX)
        printf '%s\n' '{"grants":{}}' > "${'$'}registry"
        mv -T -- "${'$'}registry" /etc/wdtt/turn-bindings.json
    fi
    if [ "${'$'}restart" = 1 ]; then systemctl restart wdtt; fi
    systemctl is-active --quiet wdtt
""".trimIndent().also { require(accountIdPattern.matches(id)) }

private val readMAXSession = """
    (() => {
        if (location.origin !== '$MAX_WEB') return null;
        const parse = value => { try { return JSON.parse(value); } catch { return value; } };
        const auth = parse(localStorage.getItem('__oneme_auth'));
        if (typeof auth?.token !== 'string') return null;
        const keys = ['__oneme_device_id', '__oneme_deviceId', 'oneme_device_id', 'deviceId', 'device_id', 'deviceID'];
        const fields = value => [value?.deviceId, value?.device_id, value?.deviceID, value?.device?.id];
        const candidates = [...fields(auth)];
        for (const key of keys) {
            const value = parse(localStorage.getItem(key));
            candidates.push(value, ...fields(value));
        }
        for (const key of Object.keys(localStorage)) {
            if (key.startsWith('__oneme_')) candidates.push(...fields(parse(localStorage.getItem(key))));
        }
        const device = candidates.find(value => typeof value === 'string' && /^[^\s]{4,128}${'$'}/.test(value));
        return {url: location.href, token: auth.token, device, agent: navigator.userAgent, locale: navigator.language,
            screen: screen.width + 'x' + screen.height + ' ' + devicePixelRatio + 'x',
            zone: Intl.DateTimeFormat().resolvedOptions().timeZone};
    })()
""".trimIndent()
