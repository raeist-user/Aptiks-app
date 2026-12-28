// Dependency-free checks: plays every game to the end with a virtual clock.
import aptiks.engine.*
import java.util.PriorityQueue
import kotlin.random.Random

class FakeHost(seed: Int) : Host {
    private class T(val at: Long, val seq: Int, val fn: () -> Unit) { var off = false }
    private var clock = 0L
    private var seq = 0
    private val queue = PriorityQueue<T>(compareBy<T> { it.at }.thenBy { it.seq })
    override val rnd = Random(seed)
    override val wiki = Wiki { title, done -> done(Result.success(WikiPage(title, GameData.wikiPairs.map { it.second }.toSet()))) }
    val sent = mutableListOf<Triple<String, String, Data>>()
    val settled = mutableListOf<Settlement>()
    override fun now() = clock
    override fun after(ms: Long, fn: () -> Unit): Cancel { val t = T(clock + ms, seq++, fn); queue += t; return Cancel { t.off = true } }
    override fun send(userId: String, event: String, data: Data) { sent += Triple(userId, event, data) }
    override fun settle(result: Settlement) { settled += result }
    fun run(limit: Long = 700_000) {
        while (queue.isNotEmpty() && queue.peek().at <= limit) { val t = queue.poll(); clock = t.at; if (!t.off) t.fn() }
    }
}

fun check(ok: Boolean, what: String) { if (!ok) error("FAILED: $what") }

fun main() {
    val me = Player("u1", "neo", "Neo", 1400)
    val other = Player("u2", "trin", "Trin", 1420)

    for (game in GAME_IDS) for (seed in 1..20) {
        val h = FakeHost(seed); val m = MatchManager(h)
        m.join(me, game, if (game == "wpmduel" && seed % 2 == 0) "sentence" else null)
        h.run()
        check(h.settled.size == 1, "$game seed $seed finishes against a bot")
        check(h.settled[0].rankings.size == 2 && h.settled[0].players.count { it.isBot } == 1, "$game rankings")
        check(!m.inMatch("u1"), "$game cleans up")
    }

    repeat(300) { s -> Questions.allTopics.forEach { Questions.generate(it, Random(s), (s % 10) / 10.0) } }

    // two humans are paired, reconnect replays, leaving hands the win over
    val h = FakeHost(1); val m = MatchManager(h)
    m.join(me, "mathduel", null); m.join(other, "mathduel", null)
    h.run(3000)
    check(h.sent.count { it.second == "match:found" } == 2, "paired")
    val before = h.sent.size
    m.disconnected("u1"); m.connected("u1")
    check(h.sent.drop(before).any { it.second == "match:event" }, "replay")
    m.leaveMatch("u1")
    check(h.settled.size == 1 && h.settled[0].rankings.first().id == "u2", "forfeit")
    check(h.settled[0].deltas.getValue("u2") > 0 && h.settled[0].deltas.getValue("u1") < 0, "rating moves")

    check(Questions.parse("−12") == -12.0 && Questions.parse("1e9") == null, "answer parsing")
    check(Questions.poly(1, -5, 6) == "x² − 5x + 6", "poly")
    println("All checks passed")
}
