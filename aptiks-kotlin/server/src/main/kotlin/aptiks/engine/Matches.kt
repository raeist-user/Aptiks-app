package aptiks.engine

import kotlin.math.abs
import kotlin.random.Random

val GAME_IDS = listOf("mathduel", "wpmduel", "wordchain", "spellthemost", "guesscountry", "wikirace")
private val QUICK = GAME_IDS - "wikirace" // 10 minutes doesn't fit quick play

fun createGame(id: String, env: Env, players: List<Player>, mode: String?): Game {
    val level = players.filter { !it.isBot }.map { it.rating }.average().toInt()
    return when (id) {
        "mathduel" -> MathDuel(env, players, level)
        "wpmduel" -> WpmDuel(env, players, mode)
        "wordchain" -> WordChain(env, players)
        "spellthemost" -> SpellTheMost(env, players)
        "guesscountry" -> GuessCountry(env, players)
        "wikirace" -> WikiRace(env, players)
        else -> error("Unknown game.")
    }
}

data class Settlement(
    val gameId: String, val players: List<Player>, val rankings: List<Ranking>,
    val deltas: Map<String, Int>, val topics: List<TopicResult>, val startedAt: Long,
)

interface Host {
    val rnd: Random
    val wiki: Wiki
    fun now(): Long
    fun after(ms: Long, fn: () -> Unit): Cancel
    fun send(userId: String, event: String, data: Data)
    fun settle(result: Settlement)
}

/** Matchmaking and match lifecycle. Not thread-safe: call everything from one game thread. */
class MatchManager(private val host: Host) {
    private class Waiting(val player: Player, val mode: String?, val joinedAt: Long) { var botTimer: Cancel? = null }
    private class Match(val id: String, val gameId: String, val mode: String?, val players: List<Player>, val startedAt: Long) {
        lateinit var game: Game
        val timers = mutableListOf<Cancel>()
        val history = mutableMapOf<String, MutableList<Pair<String, Data>>>() // replayed on reconnect
        var done = false
        val humans get() = players.filter { !it.isBot }
    }
    private class Rematch(val gameId: String, val mode: String?, val humans: List<Player>) { val requested = mutableSetOf<String>() }

    private val queues = mutableMapOf<String, MutableList<Waiting>>()
    private val matches = mutableMapOf<String, Match>()
    private val userMatch = mutableMapOf<String, String>()
    private val grace = mutableMapOf<String, Cancel>()
    private val rematches = mutableMapOf<String, Rematch>()

    fun inMatch(userId: String) = userId in userMatch

    fun join(player: Player, gameId: String, mode: String?) {
        require(gameId == "random" || gameId in GAME_IDS) { "Unknown game." }
        require(!inMatch(player.id)) { "Already in a match." }
        leaveQueue(player.id)
        val w = Waiting(player, mode, host.now())
        val q = queues.getOrPut(if (mode == null) gameId else "$gameId:$mode") { mutableListOf() }
        q += w
        host.send(player.id, "queue:waiting", mapOf("gameId" to gameId))
        w.botTimer = host.after(12000) {
            if (q.remove(w)) start(pickGame(gameId), listOf(w.player), mode)
        }
        pair(gameId, q, mode)
    }

    private fun pickGame(id: String) = if (id == "random") QUICK.random(host.rnd) else id

    // The acceptable rating gap widens the longer someone has waited.
    private fun pair(gameId: String, q: MutableList<Waiting>, mode: String?) {
        q.sortBy { it.player.rating }
        var i = 0
        while (i < q.size - 1) {
            val a = q[i]; val b = q[i + 1]
            val wait = host.now() - minOf(a.joinedAt, b.joinedAt)
            if (abs(a.player.rating - b.player.rating) <= 60 + wait / 100) {
                a.botTimer?.cancel(); b.botTimer?.cancel()
                q.remove(a); q.remove(b)
                start(pickGame(gameId), listOf(a.player, b.player), mode)
            } else i++
        }
    }

    fun leaveQueue(userId: String) {
        queues.values.forEach { q -> q.filter { it.player.id == userId }.forEach { it.botTimer?.cancel(); q.remove(it) } }
    }

    private fun start(gameId: String, humans: List<Player>, mode: String?) {
        val players = if (humans.size < 2) humans + Bots.make(host.rnd, humans) else humans
        val id = buildString { repeat(16) { append("0123456789abcdef"[host.rnd.nextInt(16)]) } }
        val m = Match(id, gameId, mode, players, host.now())
        val env = object : Env {
            override val rnd get() = host.rnd
            override val wiki get() = host.wiki
            override fun now() = host.now()
            override fun after(ms: Long, fn: () -> Unit): Cancel = host.after(ms) { if (!m.done) fn() }.also { m.timers += it }
            override fun emit(type: String, data: Data) = m.humans.forEach { emitTo(it.id, type, data) }
            override fun emitTo(id: String, type: String, data: Data) {
                if (m.humans.none { it.id == id }) return
                m.history.getOrPut(id) { mutableListOf() } += type to data
                if (userMatch[id] == m.id) host.send(id, "match:event", mapOf("matchId" to m.id, "type" to type, "data" to data))
            }
            override fun finish(rankings: List<Ranking>, topics: List<TopicResult>) = finish(m, rankings, topics)
            override fun abort() = abort(m)
        }
        m.game = createGame(gameId, env, players, mode)
        matches[id] = m
        m.humans.forEach { userMatch[it.id] = id }
        m.humans.forEach { sendFound(it.id, m, 3000) }
        env.after(3000) { m.game.begin() }
    }

    private fun sendFound(userId: String, m: Match, countdownMs: Int) = host.send(userId, "match:found", mapOf(
        "matchId" to m.id, "gameId" to m.gameId, "mode" to m.mode,
        "players" to m.players.map { it.public() }, "init" to m.game.init(), "countdownMs" to countdownMs,
    ))

    private fun cleanup(m: Match) {
        m.done = true
        m.timers.forEach { it.cancel() }
        m.humans.forEach { if (userMatch[it.id] == m.id) userMatch.remove(it.id) }
        matches.remove(m.id)
    }

    private fun finish(m: Match, rankings: List<Ranking>, topics: List<TopicResult>) {
        if (m.done) return
        val deltas = Rating.deltas(m.players, rankings)
        cleanup(m)
        val out = rankings.map { mapOf("id" to it.id, "rank" to it.rank, "score" to it.score, "detail" to it.detail) }
        m.humans.forEach { host.send(it.id, "match:end", mapOf("matchId" to m.id, "rankings" to out, "deltas" to deltas)) }
        host.settle(Settlement(m.gameId, m.players, rankings, deltas, topics, m.startedAt))
        val humans = m.humans.map { it.copy(rating = it.rating + (deltas[it.id] ?: 0), matches = it.matches + 1) }
        rematches[m.id] = Rematch(m.gameId, m.mode, humans)
        host.after(45000) { rematches.remove(m.id) }
    }

    private fun abort(m: Match) {
        if (m.done) return
        cleanup(m)
        m.humans.forEach { host.send(it.id, "match:aborted", mapOf("matchId" to m.id)) }
    }

    fun action(userId: String, matchId: String, msg: Data) {
        val m = matches[matchId] ?: return
        if (userMatch[userId] == matchId) m.game.handle(userId, msg)
    }

    fun leaveMatch(userId: String) {
        val m = matches[userMatch[userId] ?: return] ?: return
        userMatch.remove(userId)
        m.game.forfeit(userId)
    }

    fun rematch(userId: String, matchId: String) {
        val r = requireNotNull(rematches[matchId]) { "The rematch window has closed." }
        require(r.humans.any { it.id == userId }) { "You were not in that match." }
        require(!inMatch(userId)) { "Finish your current match first." }
        r.requested += userId
        val waiting = r.humans.map { it.id }.filter { it !in r.requested }
        r.humans.forEach { host.send(it.id, "match:rematch-status", mapOf("matchId" to matchId, "waiting" to waiting.size)) }
        if (waiting.isNotEmpty() || r.humans.any { inMatch(it.id) }) return
        rematches.remove(matchId)
        r.humans.forEach { leaveQueue(it.id) }
        start(r.gameId, r.humans, r.mode)
    }

    fun connected(userId: String) {
        grace.remove(userId)?.cancel()
        val m = matches[userMatch[userId] ?: return] ?: return
        sendFound(userId, m, 0)
        m.history[userId].orEmpty().forEach { (type, data) -> host.send(userId, "match:event", mapOf("matchId" to m.id, "type" to type, "data" to data)) }
    }

    fun disconnected(userId: String) {
        leaveQueue(userId)
        if (!inMatch(userId)) return
        grace.remove(userId)?.cancel()
        grace[userId] = host.after(20000) { grace.remove(userId); leaveMatch(userId) }
    }
}
