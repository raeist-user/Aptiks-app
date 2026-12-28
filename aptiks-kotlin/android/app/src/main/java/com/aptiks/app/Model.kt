package com.aptiks.app

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class Seat(val id: String, val name: String, val rating: Int)

/** Everything the current match screen shows, rebuilt from server events. */
data class Match(
    val id: String, val gameId: String, val players: List<Seat>, val init: JSONObject,
    val values: Map<String, Int> = emptyMap(), // score, hearts, solved count or typing progress
    val prompt: String = "", val question: Int = -1, val turnId: String = "", val note: String = "",
    val deadline: Long = 0, val lockedUntil: Long = 0,
    val sentence: String = "", val code: String? = null, val page: String = "", val links: List<String> = emptyList(),
    val result: JSONObject? = null,
)

class AppModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("aptiks", 0)
    private val http = OkHttpClient.Builder()
        .connectTimeout(75, TimeUnit.SECONDS).readTimeout(75, TimeUnit.SECONDS) // a sleeping free server takes about a minute
        .pingInterval(20, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null

    var token by mutableStateOf(prefs.getString("token", null)); private set
    var user by mutableStateOf<JSONObject?>(null); private set
    var error by mutableStateOf("")
    var busy by mutableStateOf(false); private set
    var online by mutableStateOf(false); private set
    var queued by mutableStateOf(false); private set
    var match by mutableStateOf<Match?>(null); private set
    var leaders by mutableStateOf<List<Seat>>(emptyList()); private set
    /** Server time minus phone time. */
    var clockOffset = 0L; private set
    val myId get() = user?.optString("id").orEmpty()

    init { if (token != null) { refresh(); connect() } }

    private fun request(path: String) = Request.Builder().url(BuildConfig.SERVER_URL + path).apply {
        token?.let { header("Authorization", "Bearer $it") }
    }

    private suspend fun call(path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val req = request(path)
        if (body != null) req.post(body.toString().toRequestBody("application/json".toMediaType()))
        http.newCall(req.build()).execute().use { res ->
            val json = runCatching { JSONObject(res.body!!.string()) }.getOrDefault(JSONObject())
            if (res.code == 401 && body == null) withContext(Dispatchers.Main) { logout() }
            check(res.isSuccessful) { json.optString("message", "Request failed (${res.code})") }
            json
        }
    }

    private fun task(block: suspend () -> Unit) = viewModelScope.launch {
        busy = true; error = ""
        try { block() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = if (e is IllegalStateException) e.message.orEmpty() else "Can't reach the server. Try again in a minute." }
        busy = false
    }

    fun signIn(register: Boolean, name: String, email: String, password: String, accept: Boolean) = task {
        val body = JSONObject().put("password", password)
        if (register) body.put("username", name).put("email", email).put("acceptTerms", accept)
        else body.put("emailOrUsername", name)
        val res = call(if (register) "/api/auth/register" else "/api/auth/login", body)
        token = res.getString("token"); user = res.getJSONObject("user")
        prefs.edit().putString("token", token).apply()
        connect()
    }

    fun refresh() = task { user = call("/api/auth/me").getJSONObject("user") }

    fun loadLeaders() = task {
        val a = call("/api/users/leaderboard").getJSONArray("players")
        leaders = (0 until a.length()).map { a.getJSONObject(it) }.map { Seat(it.getString("id"), it.getString("username"), it.getInt("rating")) }
    }

    fun logout() {
        prefs.edit().clear().apply()
        token = null; user = null; match = null; queued = false
        socket?.close(1000, null); socket = null; online = false
    }

    private fun connect() {
        if (token == null) return
        socket?.cancel()
        socket = http.newWebSocket(request("/ws").build(), object : WebSocketListener() {
            private fun onMain(ws: WebSocket, fn: () -> Unit) { viewModelScope.launch(Dispatchers.Main) { if (ws === socket) fn() } }
            override fun onOpen(webSocket: WebSocket, response: Response) = onMain(webSocket) { online = true; error = "" }
            override fun onMessage(webSocket: WebSocket, text: String) = onMain(webSocket) { receive(JSONObject(text)) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                onMain(webSocket) {
                    online = false; queued = false; error = reason
                    socket = null
                    when (code) { 1008 -> logout(); 4000 -> {}; else -> retry() }
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                onMain(webSocket) { online = false; queued = false; socket = null; retry() }
        })
    }

    private fun retry() { viewModelScope.launch { delay(3000); if (socket == null) connect() } }
    fun reconnect() { if (socket == null) connect() }

    private fun send(event: String, data: JSONObject = JSONObject()) {
        socket?.send(JSONObject().put("e", event).put("d", data).toString())
    }

    fun join(gameId: String, mode: String? = null) { error = ""; queued = true; send("queue:join", JSONObject().put("gameId", gameId).putOpt("mode", mode)) }
    fun cancelQueue() { queued = false; send("queue:leave") }
    fun act(type: String, value: String? = null, live: Boolean = false) {
        val m = match ?: return
        val msg = JSONObject().put("type", type).put("live", live)
        if (m.question >= 0) msg.put("i", m.question)
        if (value != null) msg.put(if (type == "progress" || type == "submit" && m.gameId == "wpmduel") "text" else if (type == "navigate") "title" else "value", value)
        send("match:action", JSONObject().put("matchId", m.id).put("msg", msg))
    }
    fun leaveMatch() { if (match?.result == null) send("match:leave"); match = null; refresh() }
    fun rematch() { match?.let { send("match:rematch", JSONObject().put("matchId", it.id)) } }

    private fun JSONObject.ints(): Map<String, Int> = keys().asSequence().associateWith { getInt(it) }

    private fun receive(msg: JSONObject) {
        clockOffset = msg.getLong("t") - System.currentTimeMillis()
        val d = msg.getJSONObject("d")
        when (msg.getString("e")) {
            "hello" -> if (!d.getBoolean("inMatch") && match != null && match?.result == null) { match = null; refresh() }
            "queue:waiting" -> queued = true
            "match:found" -> {
                queued = false
                val a = d.getJSONArray("players")
                val seats = (0 until a.length()).map { a.getJSONObject(it) }.map { Seat(it.getString("id"), it.getString("displayName"), it.getInt("rating")) }
                match = Match(d.getString("matchId"), d.getString("gameId"), seats, d.getJSONObject("init"), note = "Get ready…")
            }
            "match:event" -> match?.takeIf { it.id == d.getString("matchId") }?.let { match = reduce(it, d.getString("type"), d.getJSONObject("data")) }
            "match:end" -> { match = match?.takeIf { it.id == d.getString("matchId") }?.copy(result = d) ?: match; refresh() }
            "match:aborted" -> { match = null; error = "Match cancelled." }
            "match:rematch-status" -> if (d.getInt("waiting") > 0) match = match?.copy(note = "Waiting for your opponent to accept the rematch")
            "error" -> { queued = false; error = d.getString("message") }
        }
    }

    private fun name(m: Match, id: String) = if (id == myId) "You" else m.players.firstOrNull { it.id == id }?.name ?: "Opponent"

    private fun reduce(m: Match, type: String, d: JSONObject): Match {
        val id = d.optString("id")
        return when (type) {
            "q" -> m.copy(question = d.getInt("i"), prompt = d.getString("prompt"), deadline = d.getLong("deadline"), values = d.getJSONObject("scores").ints())
            "q-end" -> m.copy(values = d.getJSONObject("scores").ints(), lockedUntil = 0,
                note = "Last answer: ${d.get("answer")}" + if (d.isNull("winner")) " (time)" else " (${name(m, d.getString("winner"))})")
            "wrong" -> m.copy(lockedUntil = d.getLong("until"), note = "Wrong, wait a moment")
            "go" -> m.copy(deadline = d.getLong("endsAt"), sentence = d.optString("sentence"), note = "Go!")
            "turn" -> m.copy(turnId = id, prompt = d.getString("letter"), deadline = d.getLong("deadline"), values = d.getJSONObject("hearts").ints())
            "turn-end" -> m.copy(turnId = "", values = d.getJSONObject("hearts").ints(),
                note = if (d.getBoolean("ok")) "${name(m, id)}: ${d.getString("word")}" else "${name(m, id)} lost a heart (${d.getString("reason")})")
            "count" -> m.copy(values = m.values + (id to d.getInt("count")))
            "progress" -> m.copy(values = m.values + (id to
                if (m.init.optString("mode") == "sentence") d.getInt("index") else d.getInt("correct") * 100 / d.getInt("len")))
            "next-sentence" -> m.copy(sentence = d.getString("sentence"), question = -1)
            "accepted" -> m.copy(note = "✓ ${d.getString("value")}")
            "reject" -> m.copy(note = "✗ ${d.getString("value")}")
            "duplicate" -> m.copy(note = "Already used: ${d.getString("value")}")
            "country" -> {
                val prev = d.optJSONObject("prev")
                m.copy(code = if (d.isNull("code")) null else d.getString("code"),
                    note = prev?.let { "${if (it.getString("how") == "correct") "✓" else "Skipped:"} ${it.getString("name")}" } ?: "")
            }
            "skipvote" -> m.copy(note = "${name(m, id)} voted to skip")
            "page" -> {
                val a = d.getJSONArray("links")
                m.copy(page = d.getString("title"), links = (0 until a.length()).map { a.getString(it) }, note = "")
            }
            "page-failed" -> m.copy(note = "Couldn't load that page. Try again.")
            "moved" -> m.copy(values = m.values + (id to d.getInt("clicks")), note = "${name(m, id)} → ${d.getString("title")}")
            "left" -> m.copy(note = "${name(m, id)} left")
            else -> m
        }
    }

    override fun onCleared() { socket?.cancel() }
}
