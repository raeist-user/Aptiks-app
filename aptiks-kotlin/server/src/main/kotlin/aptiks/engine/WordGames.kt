package aptiks.engine

import kotlin.math.*

/** Turns go round the table. Each word starts with the last letter of the previous one; three hearts each. */
class WordChain(env: Env, players: List<Player>) : Game(env, players) {
    private val turnMs = 12000L
    private val hearts = players.associate { it.id to 3 }.toMutableMap()
    private val order = players.map { it.id }
    private val used = mutableSetOf<String>()
    private var required = 'a'
    private var current: String? = null
    private var timer: Cancel? = null

    override fun init() = mapOf("hearts" to 3, "order" to order)
    override fun start() { required = GameData.startLetters.random(env.rnd); openTurn(order[0]) }

    private fun alive() = order.filter { hearts.getValue(it) > 0 && !isForfeited(it) }
    private fun nextAlive(after: String): String {
        val a = alive()
        val i = order.indexOf(after)
        return (1..order.size).map { order[(i + it) % order.size] }.first { it in a }
    }

    private fun openTurn(pid: String) {
        if (state != State.RUNNING) return
        if (alive().size <= 1) return end()
        val who = if (pid in alive()) pid else nextAlive(pid)
        current = who
        env.emit("turn", mapOf("id" to who, "letter" to required.uppercase(), "deadline" to env.now() + turnMs, "hearts" to hearts.toMap()))
        timer = env.after(turnMs) { resolve(who, null, "timeout") }
        bots.firstOrNull { it.id == who }?.let(::botPlay)
    }

    override fun handle(pid: String, msg: Data) {
        if (state != State.RUNNING || msg["type"] != "word" || pid != current) return
        val w = (msg["value"] as? String)?.trim()?.lowercase().orEmpty()
        val reason = when {
            w.isEmpty() -> "empty"
            !w.all { it in 'a'..'z' } -> "invalid-chars"
            w[0] != required -> "wrong-letter"
            w in used -> "used"
            w !in GameData.words -> "not-a-word"
            else -> null
        }
        timer?.cancel()
        resolve(pid, w, reason)
    }

    private fun resolve(pid: String, word: String?, reason: String?) {
        if (state != State.RUNNING || pid != current) return
        current = null
        if (reason == null) { used += word!!; required = word.last() }
        else hearts[pid] = max(0, hearts.getValue(pid) - 1)
        env.emit("turn-end", mapOf("id" to pid, "ok" to (reason == null), "reason" to reason, "word" to word, "hearts" to hearts.toMap()))
        if (alive().size <= 1) env.after(1400) { end() }
        else { val n = nextAlive(pid); env.after(1400) { openTurn(n) } }
    }

    override fun onForfeit(id: String) {
        if (current != id) return
        timer?.cancel(); current = null
        openTurn(nextAlive(id))
    }

    private fun botPlay(bot: Player) {
        val r = env.rnd
        val skill = ((bot.rating - 700) / 1200.0).coerceIn(0.3, 1.0) * bot.form
        val think = r.range(1200, 4200) * (2 - skill) + if (hearts[bot.id] == 1) r.range(500, 1500) else 0
        env.after(min(think.toLong(), turnMs - 600)) {
            if (state != State.RUNNING || current != bot.id) return@after
            val pool = GameData.wordsByLetter[required].orEmpty().filter { it !in used }
            if (pool.isNotEmpty() && r.nextDouble() >= max(0.03, 0.22 - skill * 0.18)) handle(bot.id, mapOf("type" to "word", "value" to pool.random(r)))
        }
    }

    override fun results() = rank(players, { it.id }, compareByDescending<Player> { hearts.getValue(it.id) })
        .map { (p, rk) -> Ranking(p.id, rk, hearts.getValue(p.id)) } to emptyList<TopicResult>()
}

/** Name as many items of a category as you can in 60 seconds. */
class SpellTheMost(env: Env, players: List<Player>, val category: Category = GameData.categories.random(env.rnd)) : Game(env, players) {
    private val durationMs = 60000L
    private val lookup = category.items.flatMap { item -> item.names.map { normalize(it) to item.name } }.toMap()
    private val found = players.associate { it.id to mutableSetOf<String>() }
    private val lastAt = mutableMapOf<String, Long>()
    private var startedAt = 0L

    override fun init() = mapOf("category" to category.label, "durationMs" to durationMs)
    override fun start() {
        startedAt = env.now()
        env.emit("go", mapOf("endsAt" to startedAt + durationMs))
        env.after(durationMs) { end() }
        bots.forEach(::botPlay)
    }

    override fun handle(pid: String, msg: Data) {
        if (state != State.RUNNING || msg["type"] != "submit" || isForfeited(pid)) return
        val set = found[pid] ?: return
        val item = lookup[normalize(msg["value"])] ?: return env.emitTo(pid, "reject", mapOf("value" to msg["value"].toString().take(60)))
        if (!set.add(item)) return env.emitTo(pid, "duplicate", mapOf("value" to item))
        lastAt[pid] = env.now() - startedAt
        env.emit("count", mapOf("id" to pid, "count" to set.size))
        env.emitTo(pid, "accepted", mapOf("value" to item))
    }

    private fun botPlay(bot: Player) {
        val r = env.rnd
        val skill = ((bot.rating - 700) / 1300.0).coerceIn(0.25, 1.0) * bot.form
        val pool = category.items.shuffled(r)
        var t = r.range(800, 2200).toDouble()
        for (i in 0 until min(pool.size, (pool.size * (0.12 + skill * 0.55)).roundToInt())) {
            t += r.range(900, 2600) * (1 + i * 0.02) / (0.6 + skill)
            if (t > durationMs - 300) break
            env.after(t.toLong()) { handle(bot.id, mapOf("type" to "submit", "value" to pool[i].name)) }
        }
    }

    override fun results() = rank(players, { it.id },
        compareByDescending<Player> { found.getValue(it.id).size }.thenBy { lastAt[it.id] ?: durationMs })
        .map { (p, rk) -> Ranking(p.id, rk, found.getValue(p.id).size) } to emptyList<TopicResult>()
}

/** Typing race. "paragraph": most correct characters in 30 s. "sentence": first through 10 sentences. */
class WpmDuel(env: Env, players: List<Player>, mode: String?) : Game(env, players) {
    private class Progress { var correct = 0; var index = 0; var wpm = 0; var ms = Long.MAX_VALUE; var lastAt = -1000L; var done = false }
    private val sentenceMode = mode == "sentence"
    private val paragraph = GameData.paragraphs.random(env.rnd)
    private val sentences = GameData.sentences.shuffled(env.rnd).take(10)
    private val progress = players.associate { it.id to Progress() }
    private var startedAt = 0L

    override fun init() = if (sentenceMode) mapOf("mode" to "sentence", "total" to sentences.size) else mapOf("mode" to "paragraph", "text" to paragraph)

    override fun start() {
        startedAt = env.now()
        if (sentenceMode) {
            env.emit("go", mapOf("sentence" to sentences[0], "endsAt" to startedAt + 150000))
            env.after(150000) { end() }
            bots.forEach { botSentence(it) }
        } else {
            env.emit("go", mapOf("endsAt" to startedAt + 30000))
            env.after(30000) { end() }
            bots.forEach { botParagraph(it, (it.wpm * 5 / 60).coerceIn(0.8, 14.0) * env.rnd.logn(0.08)) }
        }
    }

    override fun handle(pid: String, msg: Data) {
        if (state != State.RUNNING || isForfeited(pid)) return
        val p = progress[pid] ?: return
        if (p.done) return
        val text = msg["text"] as? String ?: return
        val now = env.now()
        if (msg["type"] == "progress") {
            if (now - p.lastAt < 120) return
            p.lastAt = now
            val target = if (sentenceMode) sentences[p.index] else paragraph
            val correct = commonPrefix(text, target)
            if (!sentenceMode) {
                p.correct = max(p.correct, correct)
                p.wpm = if (now > startedAt) (p.correct / 5.0 / ((now - startedAt) / 60000.0)).roundToInt() else 0
                p.done = correct >= paragraph.length
            }
            env.emit("progress", mapOf("id" to pid, "index" to p.index, "correct" to correct, "len" to target.length, "wpm" to p.wpm))
            if (!sentenceMode && players.all { isForfeited(it.id) || progress.getValue(it.id).done }) end()
        } else if (msg["type"] == "submit" && sentenceMode) {
            if (commonPrefix(text.trim(), sentences[p.index]) < sentences[p.index].length) return
            p.index++
            if (p.index >= sentences.size) {
                p.done = true; p.ms = now - startedAt
                p.wpm = (sentences.sumOf { it.trim().split(Regex("\\s+")).size } / (p.ms / 60000.0)).roundToInt()
                end()
            } else {
                env.emit("progress", mapOf("id" to pid, "index" to p.index, "correct" to 0, "len" to sentences[p.index].length, "wpm" to 0))
                env.emitTo(pid, "next-sentence", mapOf("index" to p.index, "sentence" to sentences[p.index]))
            }
        }
    }

    private fun botParagraph(bot: Player, cps: Double) {
        env.after(env.rnd.range(180, 500).toLong()) {
            if (state != State.RUNNING || isForfeited(bot.id)) return@after
            val i = min(paragraph.length, ((env.now() - startedAt) / 1000.0 * cps).roundToInt())
            handle(bot.id, mapOf("type" to "progress", "text" to paragraph.take(i)))
            if (i < paragraph.length) botParagraph(bot, cps)
        }
    }

    private fun botSentence(bot: Player) {
        val p = progress.getValue(bot.id)
        if (state != State.RUNNING || isForfeited(bot.id) || p.index >= sentences.size) return
        val target = sentences[p.index]
        val cps = (bot.wpm * 5 / 60).coerceIn(0.8, 14.0) * env.rnd.logn(0.1)
        env.after((target.length / cps * 1000).toLong() + env.rnd.range(200, 700)) {
            handle(bot.id, mapOf("type" to "submit", "text" to target))
            env.after(env.rnd.range(150, 400).toLong()) { botSentence(bot) }
        }
    }

    override fun results(): Pair<List<Ranking>, List<TopicResult>> {
        fun p(x: Player) = progress.getValue(x.id)
        val cmp = if (sentenceMode) compareByDescending<Player> { p(it).index }.thenBy { p(it).ms } else compareByDescending<Player> { p(it).correct }
        return rank(players, { it.id }, cmp).map { (pl, rk) ->
            Ranking(pl.id, rk, if (sentenceMode) p(pl).index else p(pl).correct, mapOf("wpm" to p(pl).wpm))
        } to emptyList<TopicResult>()
    }
}
