// Pure Kotlin: no web or database libraries, so the game rules can be tested on their own.
package aptiks.engine

import kotlin.math.*
import kotlin.random.Random

typealias Data = Map<String, Any?>

data class Player(
    val id: String, val username: String, val displayName: String, val rating: Int,
    val matches: Int = 0, val isBot: Boolean = false, val wpm: Double = 40.0, val form: Double = 1.0,
) {
    fun public(): Data = mapOf("id" to id, "username" to username, "displayName" to displayName, "rating" to rating, "isBot" to isBot)
}

data class Ranking(val id: String, val rank: Int, val score: Int, val detail: Data = emptyMap())
data class TopicResult(val topic: String, val winner: String?)

fun interface Cancel { fun cancel() }

data class WikiPage(val title: String, val links: Set<String>)
fun wikiNorm(t: String) = t.trim().replace('_', ' ').replace(Regex("\\s+"), " ").lowercase()

/** Looks up a Wikipedia page. The callback must run on the game thread. */
fun interface Wiki { fun page(title: String, done: (Result<WikiPage>) -> Unit) }

/** The only way a game touches the outside world. */
interface Env {
    val rnd: Random
    val wiki: Wiki
    fun now(): Long
    fun after(ms: Long, fn: () -> Unit): Cancel
    fun emit(type: String, data: Data)
    fun emitTo(id: String, type: String, data: Data)
    fun finish(rankings: List<Ranking>, topics: List<TopicResult> = emptyList())
    fun abort()
}

enum class State { COUNTDOWN, RUNNING, ENDED }

abstract class Game(protected val env: Env, val players: List<Player>) {
    var state = State.COUNTDOWN
        protected set
    private val forfeited = mutableSetOf<String>()
    val bots get() = players.filter { it.isBot }
    fun isForfeited(id: String) = id in forfeited

    open fun init(): Data = emptyMap()
    fun begin() {
        if (state != State.COUNTDOWN) return
        state = State.RUNNING
        start()
    }
    protected abstract fun start()
    abstract fun handle(pid: String, msg: Data)
    protected abstract fun results(): Pair<List<Ranking>, List<TopicResult>>

    fun end() {
        if (state == State.ENDED) return
        state = State.ENDED
        val (rankings, topics) = results()
        env.finish(rankings, topics)
    }

    fun forfeit(id: String) {
        if (state == State.ENDED || id in forfeited || players.none { it.id == id }) return
        forfeited += id
        env.emit("left", mapOf("id" to id))
        val alive = players.filter { it.id !in forfeited }
        if (alive.none { !it.isBot }) { state = State.ENDED; env.abort() }
        else if (alive.size < 2) end()
        else onForfeit(id)
    }
    protected open fun onForfeit(id: String) {}

    /** cmp < 0 means a is better. Players who left go last; equal means equal rank. */
    protected fun <T> rank(entries: List<T>, id: (T) -> String, cmp: Comparator<T>): List<Pair<T, Int>> {
        val (gone, active) = entries.partition { isForfeited(id(it)) }
        val out = mutableListOf<Pair<T, Int>>()
        var offset = 0
        for (group in listOf(active.sortedWith(cmp), gone.sortedWith(cmp))) {
            group.forEachIndexed { i, e ->
                val tied = i > 0 && cmp.compare(group[i - 1], e) == 0
                out += e to (if (tied) out.last().second else offset + i + 1)
            }
            offset += group.size
        }
        return out
    }
}

// ---------- randomness helpers ----------
fun Random.range(min: Int, max: Int) = nextInt(min, max + 1)
fun Random.gauss(): Double = sqrt(-2 * ln(1.0 - nextDouble())) * cos(2 * PI * nextDouble())
fun Random.logn(sigma: Double) = exp(gauss() * sigma)

fun commonPrefix(a: String, b: String): Int {
    var i = 0
    while (i < min(a.length, b.length) && a[i] == b[i]) i++
    return i
}

fun normalize(s: Any?) = (s?.toString() ?: "").lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

// ---------- rating (Elo for 2..n players, bots count half) ----------
object Rating {
    private const val MIN = 100
    private fun expected(a: Int, b: Int) = 1.0 / (1 + 10.0.pow((b - a) / 400.0))

    fun deltas(players: List<Player>, rankings: List<Ranking>): Map<String, Int> {
        val rank = rankings.associate { it.id to it.rank }
        if (players.size < 2) return emptyMap()
        return players.filter { !it.isBot }.associate { p ->
            val others = players.filter { it.id != p.id }
            val sum = others.sumOf { q ->
                val mine = rank.getValue(p.id); val theirs = rank.getValue(q.id)
                val s = if (mine < theirs) 1.0 else if (mine == theirs) 0.5 else 0.0
                (if (q.isBot) 0.5 else 1.0) * (s - expected(p.rating, q.rating))
            }
            val k = if (p.matches < 10) 44 else 32
            p.id to max(floor(k * sum / others.size + 0.5).toInt(), MIN - p.rating)
        }
    }
}

// ---------- bots ----------
object Bots {
    private val adj = "quiet swift lucky calm neon pixel cosmic rapid silent bright wild nimble brave misty urban solar lunar crisp sharp mellow".split(" ")
    private val noun = "fox otter falcon panda comet tiger raven wolf koala orbit ember maple cipher nova atlas echo drift spark quill pebble".split(" ")

    fun make(rnd: Random, humans: List<Player>): Player {
        val avg = humans.map { it.rating }.average()
        val rating = (avg + rnd.gauss() * 70 - 15).coerceIn(400.0, 3000.0).toInt() // slightly beatable
        val form = rnd.logn(0.1).coerceIn(0.75, 1.3)
        val name = adj.random(rnd) + noun.random(rnd) + rnd.range(10, 99)
        val wpm = (28 + (rating - 800) * 0.055).coerceIn(20.0, 120.0) * form
        return Player("bot_" + rnd.nextLong().toULong().toString(16), name, name, rating, isBot = true, wpm = wpm, form = form)
    }
}
