package aptiks.engine

import kotlin.math.*

/** Everyone gets the same sequence of country globes and moves through it at their own pace. */
class GuessCountry(env: Env, players: List<Player>) : Game(env, players) {
    private val durationMs = 90000L
    val sequence = GameData.countries.shuffled(env.rnd).take(40)
    private val lookup = sequence.flatMapIndexed { i, c -> c.names.map { normalize(it) to i } }.toMap()
    private val index = players.associate { it.id to 0 }.toMutableMap()
    private val score = players.associate { it.id to 0 }.toMutableMap()
    private val solvedAt = mutableMapOf<String, Long>()
    private val votes = mutableMapOf<Int, MutableSet<String>>()
    private var startedAt = 0L

    override fun init() = mapOf("total" to sequence.size)
    override fun start() {
        startedAt = env.now()
        env.emit("go", mapOf("endsAt" to startedAt + durationMs))
        players.forEach { send(it.id, null) }
        env.after(durationMs) { end() }
        bots.forEach(::botPlay)
    }

    private fun send(pid: String, prev: Data?) {
        val i = index.getValue(pid)
        env.emitTo(pid, "country", mapOf("index" to i, "total" to sequence.size, "code" to sequence.getOrNull(i)?.code, "prev" to prev))
    }

    /** A map is skipped once more than half the players agree; bots always agree. */
    private fun checkSkips() {
        for ((pos, v) in votes.entries.toList().map { it.key to it.value }) {
            val active = players.filter { !isForfeited(it.id) }
            val humans = active.filter { !it.isBot }
            val have = humans.count { it.id in v || index.getValue(it.id) > pos }
            if (have == 0 || have + (active.size - humans.size) < active.size / 2 + 1) continue
            votes.remove(pos)
            for (p in humans) if (index.getValue(p.id) == pos) {
                index[p.id] = pos + 1
                send(p.id, mapOf("name" to sequence[pos].name, "how" to "skipped"))
            }
        }
    }

    override fun onForfeit(id: String) = checkSkips()

    override fun handle(pid: String, msg: Data) {
        if (state != State.RUNNING || isForfeited(pid)) return
        val i = index[pid] ?: return
        val want = sequence.getOrNull(i) ?: return
        if (msg["type"] == "skip") {
            if (players.first { it.id == pid }.isBot) return
            votes.getOrPut(i) { mutableSetOf() } += pid
            env.emit("skipvote", mapOf("id" to pid, "index" to i))
            return checkSkips()
        }
        if (msg["type"] != "guess") return
        if (lookup[normalize(msg["value"])] != i) return env.emitTo(pid, "reject", mapOf("value" to msg["value"].toString().take(60)))
        index[pid] = i + 1
        score[pid] = score.getValue(pid) + 1
        solvedAt[pid] = env.now() - startedAt
        env.emit("count", mapOf("id" to pid, "count" to score[pid]))
        send(pid, mapOf("name" to want.name, "how" to "correct"))
        checkSkips()
    }

    private fun botPlay(bot: Player) {
        if (state != State.RUNNING || isForfeited(bot.id)) return
        val c = sequence.getOrNull(index.getValue(bot.id)) ?: return
        val r = env.rnd
        val skill = ((bot.rating - 700) / 1300.0).coerceIn(0.2, 1.0) * bot.form
        val knows = r.nextDouble() < 0.35 + skill * 0.55
        val think = if (knows) (1400 + r.nextDouble() * 2600) / (0.5 + skill) else 3000 + r.nextDouble() * 4000
        env.after(think.toLong()) {
            if (knows) handle(bot.id, mapOf("type" to "guess", "value" to c.name))
            botPlay(bot)
        }
    }

    override fun results() = rank(players, { it.id },
        compareByDescending<Player> { score.getValue(it.id) }.thenBy { solvedAt[it.id] ?: 0 })
        .map { (p, rk) -> Ranking(p.id, rk, score.getValue(p.id)) } to emptyList<TopicResult>()
}

/** Get from the start article to the target by following real Wikipedia links. */
class WikiRace(env: Env, players: List<Player>, pair: Pair<String, String> = GameData.wikiPairs.random(env.rnd)) : Game(env, players) {
    private val startPage = pair.first
    private val target = pair.second
    private val durationMs = 600_000L
    private val maxClicks = 40
    private val path = players.associate { it.id to mutableListOf(pair.first) }
    private val busy = mutableSetOf<String>()
    private val finishedAt = mutableMapOf<String, Long>()
    private var startedAt = 0L

    override fun init() = mapOf("start" to startPage, "target" to target)
    override fun start() {
        startedAt = env.now()
        env.emit("go", mapOf("endsAt" to startedAt + durationMs))
        players.forEach { sendPage(it) }
        env.after(durationMs) { end() }
        bots.forEach(::botPlay)
    }

    private fun sendPage(p: Player) {
        if (p.isBot) return
        val at = path.getValue(p.id).last()
        env.wiki.page(at) { res ->
            if (state != State.RUNNING || path.getValue(p.id).last() != at) return@page
            res.onSuccess { env.emitTo(p.id, "page", mapOf("title" to it.title, "links" to it.links.sorted())) }
                .onFailure { env.emitTo(p.id, "page-failed", mapOf("title" to at)) }
        }
    }

    override fun handle(pid: String, msg: Data) {
        if (state != State.RUNNING || isForfeited(pid)) return
        val me = players.firstOrNull { it.id == pid } ?: return
        if (msg["type"] == "reload") return sendPage(me)
        if (msg["type"] != "navigate" || pid in busy || pid in finishedAt) return
        val trail = path.getValue(pid)
        if (trail.size > maxClicks) return
        val wanted = (msg["title"] as? String)?.takeIf { it.isNotBlank() } ?: return
        busy += pid
        env.wiki.page(trail.last()) { from ->
            val ok = from.getOrNull()?.links?.any { wikiNorm(it) == wikiNorm(wanted) } == true
            if (!ok || state != State.RUNNING || isForfeited(pid)) {
                busy -= pid
                if (from.isFailure) env.emitTo(pid, "page-failed", mapOf("title" to wanted))
                return@page
            }
            env.wiki.page(wanted) { to ->
                busy -= pid
                if (state != State.RUNNING || isForfeited(pid)) return@page
                val title = to.getOrNull()?.title ?: return@page env.emitTo(pid, "page-failed", mapOf("title" to wanted))
                trail += title
                env.emit("moved", mapOf("id" to pid, "title" to title, "clicks" to trail.size - 1))
                if (wikiNorm(title) == wikiNorm(target)) { finishedAt[pid] = env.now() - startedAt; end() } else sendPage(me)
            }
        }
    }

    private fun botPlay(bot: Player, visited: MutableSet<String> = mutableSetOf(wikiNorm(startPage))) {
        env.after(env.rnd.range(1500, 4500).toLong()) {
            if (state != State.RUNNING || isForfeited(bot.id)) return@after
            env.wiki.page(path.getValue(bot.id).last()) { res ->
                val links = res.getOrNull()?.links?.filter { wikiNorm(it) !in visited }.orEmpty()
                if (links.isEmpty() || state != State.RUNNING) return@page
                val skill = ((bot.rating - 700) / 1300.0).coerceIn(0.2, 1.0)
                val words = target.lowercase().split(Regex("\\W+")).filter { it.length > 3 }
                val scored = links.map { l ->
                    l to if (wikiNorm(l) == wikiNorm(target)) 1000.0 else words.count { it in l.lowercase() } + env.rnd.nextDouble() * (1 - skill) * 3
                }.sortedByDescending { it.second }
                val choice = scored[env.rnd.nextInt(min(((1 - skill) * 6).roundToInt() + 1, scored.size))].first
                visited += wikiNorm(choice)
                handle(bot.id, mapOf("type" to "navigate", "title" to choice))
                botPlay(bot, visited)
            }
        }
    }

    override fun results(): Pair<List<Ranking>, List<TopicResult>> {
        val cmp = compareBy<Player> { finishedAt[it.id] ?: Long.MAX_VALUE }
        return rank(players, { it.id }, cmp).map { (p, rk) ->
            Ranking(p.id, rk, if (p.id in finishedAt) 1 else 0, mapOf("clicks" to path.getValue(p.id).size - 1))
        } to emptyList<TopicResult>()
    }
}
