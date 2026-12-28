// Connects the pure engine to WebSockets, MongoDB and Wikipedia. All game state lives on one thread.
package aptiks.server

import aptiks.engine.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class WikipediaClient(private val gameThread: java.util.concurrent.Executor) : Wiki {
    private val http = HttpClient.newHttpClient()
    private val cache = ConcurrentHashMap<String, Pair<Long, WikiPage>>()

    override fun page(title: String, done: (Result<WikiPage>) -> Unit) {
        val hit = cache[wikiNorm(title)]?.takeIf { System.currentTimeMillis() - it.first < 600_000 }
        if (hit != null) { gameThread.execute { done(Result.success(hit.second)) }; return }
        val url = "https://en.wikipedia.org/w/api.php?action=query&format=json&formatversion=2&redirects=1" +
            "&prop=links&pllimit=max&plnamespace=0&titles=" + URLEncoder.encode(title, Charsets.UTF_8)
        val request = HttpRequest.newBuilder(URI(url)).header("User-Agent", "Aptiks-WikiRace/1.0")
            .timeout(java.time.Duration.ofSeconds(10)).build()
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete { response, error ->
            val result = runCatching {
                if (error != null) throw error
                val page = Json.parseToJsonElement(response.body()).jsonObject["query"]!!.jsonObject["pages"]!!.jsonArray[0].jsonObject
                require("missing" !in page) { "Page not found" }
                val links = page["links"]?.jsonArray?.map { it.jsonObject["title"]!!.jsonPrimitive.content }?.toSet().orEmpty()
                WikiPage(page["title"]!!.jsonPrimitive.content, links)
            }
            result.onSuccess {
                if (cache.size > 500) cache.clear()
                cache[wikiNorm(title)] = System.currentTimeMillis() to it
            }
            gameThread.execute { done(result) }
        }
    }
}

class GameServer(private val db: Db, private val auth: Auth) : Host {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbox = HashMap<String, Channel<String>>() // one live connection per user; game thread only

    override val rnd: Random = Random.Default
    override val wiki: Wiki = WikipediaClient(executor)
    private val matches = MatchManager(this)

    private fun safely(fn: () -> Unit) { try { fn() } catch (e: Exception) { e.printStackTrace() } }
    override fun now() = System.currentTimeMillis()
    override fun after(ms: Long, fn: () -> Unit): Cancel {
        val task = executor.schedule({ safely(fn) }, ms.coerceAtLeast(0), TimeUnit.MILLISECONDS)
        return Cancel { task.cancel(false) }
    }

    // "t" is the server clock, so phones can draw countdowns correctly even if their own clock is off.
    override fun send(userId: String, event: String, data: Data) {
        outbox[userId]?.trySend(toJson(mapOf("e" to event, "d" to data, "t" to now())).toString())
    }

    override fun settle(result: Settlement) {
        io.launch { runCatching { db.settle(result) }.onFailure { it.printStackTrace() } }
    }

    suspend fun connect(userId: String, out: Channel<String>) = withContext(dispatcher) {
        outbox.put(userId, out)?.close() // a newer phone or tab replaces the older one
        send(userId, "hello", mapOf("inMatch" to matches.inMatch(userId)))
        matches.connected(userId)
    }

    suspend fun disconnect(userId: String, out: Channel<String>) = withContext(dispatcher) {
        if (outbox[userId] === out) { outbox.remove(userId); matches.disconnected(userId) }
    }

    suspend fun receive(userId: String, token: String, raw: String) {
        try {
            val msg = Json.parseToJsonElement(raw).jsonObject
            val event = msg.str("e") ?: return
            val d = msg["d"] as? JsonObject ?: JsonObject(emptyMap())
            // Re-check the account before starting anything new (bans, password changes).
            val user = if (event == "queue:join" || event == "match:rematch") auth.authenticate(token) else null
            withContext(dispatcher) {
                when (event) {
                    "queue:join" -> matches.join(user!!.toPlayer(), d.str("gameId") ?: "random", d.str("mode")?.takeIf { it == "sentence" })
                    "queue:leave" -> matches.leaveQueue(userId)
                    "match:action" -> d.str("matchId")?.let { id -> (d["msg"] as? JsonObject)?.let { matches.action(userId, id, fromJson(it) as Data) } }
                    "match:leave" -> matches.leaveMatch(userId)
                    "match:rematch" -> matches.rematch(userId, d.str("matchId") ?: "")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val text = if (e is IllegalArgumentException || e is ApiError) e.message else "Something went wrong."
            withContext(dispatcher) { send(userId, "error", mapOf("message" to text)) }
        }
    }
}
