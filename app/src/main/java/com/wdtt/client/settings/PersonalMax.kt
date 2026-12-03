package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class PersonalMax(context: Context) {
    private val app = context.applicationContext
    private val values = app.getSharedPreferences("personal_max", Context.MODE_PRIVATE)
    private val secrets = SecureStringStore(app)

    fun group(): String? = load()?.optString("group_id")?.takeIf(String::isNotBlank)

    suspend fun bind(account: JSONObject) = mutex.withLock {
        require(account.getString("group_id").matches(Regex("-?[0-9]{1,63}")))
        save(account)
    }

    private fun load(): JSONObject? = values.getString("session", null)?.let {
        JSONObject(checkNotNull(secrets.decrypt(it)) { "Привяжите MAX повторно" })
    }

    private fun save(account: JSONObject) {
        check(values.edit().putString("session", secrets.encrypt(account.toString())).commit()) { "Не удалось сохранить MAX" }
    }

    suspend fun credentials(): VkTurnCreds = mutex.withLock {
        withContext(Dispatchers.IO) {
            val account = checkNotNull(load()) { "Привяжите свой аккаунт MAX" }
            val authorization = authorize(account)
            val device = account.getString("device_id")
            val data = JSONObject().put("auth_token", authorization).put("client_type", "SDK_JS")
                .put("client_version", "1.1").put("device_id", device).put("version", 3)
            val key = retry { calls("auth.anonymLogin", "session_data" to data.toString()) }.getString("session_key")
            var conversation = account.optString("conversation_id")
            fun createCall(): String {
                val id = UUID.randomUUID().toString()
                val payload = JSONObject().put("chat_id", account.getString("group_id")).put("is_video", false)
                // MAX часто отвечает на startConversation ошибкой (1114), но TURN по своему id выдаёт.
                val started = runCatching {
                    calls("vchat.startConversation", "session_key" to key, "conversationId" to id,
                        "isVideo" to "false", "protocolVersion" to "5", "payload" to payload.toString())
                }.getOrNull() ?: return id
                return started.optString("id").takeIf { it.length == 36 }
                    ?: started.optString("conversationId").takeIf { it.length == 36 } ?: id
            }
            if (conversation.isBlank()) conversation = createCall()
            val response = try {
                calls("vchat.getConversationParams", "session_key" to key, "conversationId" to conversation)
            } catch (_: CallGone) {
                conversation = createCall()
                calls("vchat.getConversationParams", "session_key" to key, "conversationId" to conversation)
            }
            val candidates = buildList {
                response.optJSONObject("turn_server")?.let(::add)
                for (field in listOf("turn_servers", "iceServers")) {
                    val array = response.optJSONArray(field) ?: continue
                    for (i in 0 until array.length()) array.optJSONObject(i)?.let(::add)
                }
            }
            val result = checkNotNull(candidates.firstNotNullOfOrNull { turn ->
                val user = turn.optString("username")
                val password = turn.optString("credential").ifBlank { turn.optString("password") }
                val urls = when (val value = turn.opt("urls")) {
                    is JSONArray -> (0 until value.length()).map { value.optString(it) }
                    is String -> listOf(value)
                    else -> listOf(turn.optString("url"))
                }.filter { it.startsWith("turn:") }.take(8)
                VkTurnCreds(user, password, urls).takeIf { user.isNotBlank() && password.isNotBlank() && urls.isNotEmpty() }
            }) { "MAX не выдал TURN" }
            if (account.optString("conversation_id") != conversation) save(account.put("conversation_id", conversation))
            result
        }
    }

    private suspend fun authorize(account: JSONObject): String = withTimeoutOrNull(15_000) {
        val messages = Channel<String>(32)
        val socket = http.newWebSocket(Request.Builder().url("wss://api.oneme.ru/websocket")
            .header("Origin", "https://web.max.ru").build(), object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.length > 1_048_576 || messages.trySend(text).isFailure) {
                        messages.close(IllegalStateException("Некорректный ответ MAX"))
                        webSocket.cancel()
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    messages.close(IllegalStateException("MAX недоступен"))
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { messages.close() }
            })
        try {
            var seq = 0
            suspend fun exchange(op: Int, payload: JSONObject): JSONObject {
                val id = ++seq
                check(socket.send(JSONObject().put("ver", 11).put("cmd", 0).put("seq", id).put("opcode", op)
                    .put("payload", payload).toString())) { "MAX разорвал соединение" }
                repeat(32) {
                    val answer = JSONObject(messages.receive())
                    if (answer.optInt("seq") == id && answer.optInt("opcode") == op) {
                        check(answer.optInt("cmd") != 3) { "MAX отклонил сессию. Привяжите аккаунт повторно." }
                        if (answer.optInt("cmd") == 1) return answer.optJSONObject("payload") ?: JSONObject()
                    }
                }
                error("MAX не ответил на запрос")
            }
            exchange(6, JSONObject().put("deviceId", account.getString("device_id")).put("userAgent", account.getJSONObject("user_agent")))
            val login = JSONObject().put("token", account.getString("token")).put("interactive", true)
            listOf("chatsCount", "chatsSync", "contactsSync", "presenceSync", "draftsSync").forEach { login.put(it, 0) }
            val reply = exchange(19, login)
            val updated = reply.optJSONObject("tokenAttrs")?.optJSONObject("LOGIN")?.optString("token").orEmpty()
                .ifBlank { reply.optString("token") }
            if (updated.isNotBlank() && updated != account.getString("token")) save(account.put("token", updated))
            val token = exchange(158, JSONObject()).optString("token")
            check(token.isNotBlank() && token != account.getString("token")) { "MAX не выдал токен звонка" }
            token
        } finally { socket.cancel(); messages.cancel() }
    } ?: error("MAX не ответил вовремя")

    private fun calls(method: String, vararg fields: Pair<String, String>): JSONObject {
        val body = FormBody.Builder().add("method", method).add("format", "JSON").add("application_key", "CNHIJPLGDIHBABABA")
        fields.forEach { (key, value) -> body.add(key, value) }
        val request = Request.Builder().url("https://calls.okcdn.ru/fb.do").header("Origin", "https://web.max.ru")
            .post(body.build()).build()
        return http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Сервис звонков MAX недоступен" }
            val source = checkNotNull(response.body).source()
            check(!source.request(1_048_577)) { "Слишком большой ответ MAX" }
            val json = JSONObject(source.readUtf8())
            if (method == "vchat.getConversationParams" && json.optInt("error_code") == 951) throw CallGone()
            check(listOf("error", "error_code", "error_msg").all { json.optString(it) in listOf("", "null", "false", "0") }) {
                "MAX отклонил операцию звонка. Проверьте группу и сессию."
            }
            json
        }
    }

    private fun <T> retry(block: () -> T): T {
        repeat(2) { attempt -> runCatching(block).onSuccess { return it }; Thread.sleep(250L * (attempt + 1)) }
        return block()
    }

    private class CallGone : Exception()
    companion object {
        const val TURN_KEY = "personal-max"
        const val MAX_WORKERS = 100
        private val mutex = Mutex()
        private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }
}
