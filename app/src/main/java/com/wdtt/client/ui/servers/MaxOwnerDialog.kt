package com.wdtt.client.ui

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.wdtt.client.ManagedServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val MAX_WEB = "https://web.max.ru"
private val groupIdPattern = Regex("-?[0-9]{1,63}")
private val accountIdPattern = Regex("[A-Za-z0-9_-]{1,64}")

@Composable
internal fun MaxOwnerDialog(server: ManagedServer, existingId: String? = null, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf(existingId ?: "max-owner") }
    var group by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var view by remember { mutableStateOf<WebView?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("${if (existingId == null) "Привязать" else "Обновить"} MAX · ${server.name.ifBlank { server.ip }}") },
        text = {
            Column {
                if (!opened) {
                    OutlinedTextField(account, { account = it.take(64) }, enabled = existingId == null, label = { Text("ID аккаунта на VPS") }, singleLine = true)
                    OutlinedTextField(group, { group = it.take(64) }, label = { Text("ID группы MAX") }, singleLine = true)
                    Text("Войдите в свой аккаунт. Сессия будет сохранена на VPS по SSH. При первой настройке служба MRTT перезапустится.")
                } else {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(360.dp),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                                        val uri = r.url
                                        val host = uri.host.orEmpty()
                                        return uri.scheme != "https" || uri.userInfo != null ||
                                            uri.port !in listOf(-1, 443) ||
                                            !(host == "web.max.ru" || host == "id.vk.com" || host == "id.vk.ru")
                                    }
                                }
                                loadUrl("$MAX_WEB/$group")
                                view = this
                            }
                        },
                        onReset = null,
                        onRelease = { it.stopLoading(); it.destroy(); view = null },
                    )
                }
                if (message.isNotEmpty()) Text(message)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && accountIdPattern.matches(account) && groupIdPattern.matches(group),
                onClick = {
                    if (!opened) {
                        opened = true
                    } else {
                        val browser = view ?: return@TextButton
                        val uri = Uri.parse(browser.url.orEmpty())
                        if (uri.scheme != "https" || uri.host != "web.max.ru" || uri.port !in listOf(-1, 443)) {
                            message = "Завершите вход и вернитесь к группе в MAX."
                            return@TextButton
                        }
                        busy = true
                        val accountId = account
                        val groupId = group
                        browser.evaluateJavascript(readMAXSession) { response ->
                            scope.launch {
                                try {
                                    val session = JSONObject(response.orEmpty())
                                    val token = session.getString("token")
                                    val device = session.getString("device")
                                    require(token.length in 32..8192 && token.none(Char::isWhitespace) &&
                                        device.length in 4..128 && device.none(Char::isWhitespace))
                                    val agent = JSONObject()
                                        .put("deviceType", "WEB").put("pushDeviceType", "WEBPUSH")
                                        .put("appVersion", "26.10.3").put("deviceName", "Android WebView")
                                        .put("osVersion", android.os.Build.VERSION.RELEASE)
                                        .put("headerUserAgent", session.getString("agent"))
                                        .put("locale", session.getString("locale"))
                                        .put("deviceLocale", session.getString("locale"))
                                        .put("screen", session.getString("screen"))
                                        .put("timezone", session.getString("zone"))
                                    val body = JSONObject().put("transport", "web").put("group_id", groupId)
                                        .put("token", token).put("device_id", device).put("user_agent", agent)
                                        .toString().toByteArray()
                                    try {
                                        withContext(Dispatchers.IO) {
                                            ManagedServerSSH.connect(context, server).use { ssh ->
                                                ssh.runRoot(providerImportCommand(accountId), body)
                                            }
                                        }
                                    } finally {
                                        body.fill(0)
                                    }
                                    opened = false
                                    message = "Сессия сохранена на VPS: $accountId. Назначьте этот ID в ключе доступа MAX."
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    message = if (e is IllegalArgumentException || e is org.json.JSONException)
                                        "MAX ещё не предоставил данные сессии. Завершите вход на странице."
                                    else "Не удалось сохранить сессию. Проверьте SSH и обновите сервер MRTT."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                },
            ) { Text(if (busy) "Сохранение…" else if (opened) "Сохранить на VPS" else "Открыть MAX") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Закрыть") } },
    )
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
        return {token: auth.token, device, agent: navigator.userAgent, locale: navigator.language,
            screen: screen.width + 'x' + screen.height + ' ' + devicePixelRatio + 'x',
            zone: Intl.DateTimeFormat().resolvedOptions().timeZone};
    })()
""".trimIndent()
