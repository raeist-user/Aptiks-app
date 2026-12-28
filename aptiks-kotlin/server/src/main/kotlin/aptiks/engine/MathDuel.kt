package aptiks.engine

import kotlin.math.*
import kotlin.random.Random

/** Ten questions, first correct answer takes the point. A wrong answer locks you out briefly. */
object Questions {
    data class Q(val prompt: String, val answer: Long, val baseMs: Double, val topic: String = "")
    private data class Band(val min: Int, val label: String, val topics: List<String>)
    private val bands = listOf(
        Band(0, "Arithmetic", listOf("add", "sub", "mul", "div", "mixed")),
        Band(1200, "Quadratics", listOf("quad_roots", "quad_vieta", "quad_eval", "quad_disc")),
        Band(1500, "Algebra & sequences", listOf("percent", "simul", "powers", "seq_sum", "seq_term")),
        Band(1800, "Calculus & counting", listOf("deriv", "limit", "comb", "perm")),
        Band(2100, "Advanced", listOf("integral", "det2", "log", "deriv2")),
    )
    val labels = mapOf(
        "add" to "Addition", "sub" to "Subtraction", "mul" to "Multiplication", "div" to "Division", "mixed" to "Order of operations",
        "quad_roots" to "Quadratic roots", "quad_vieta" to "Sum / product of roots", "quad_eval" to "Evaluate f(x)", "quad_disc" to "Discriminant",
        "percent" to "Percentages", "simul" to "Simultaneous equations", "powers" to "Powers & roots", "seq_sum" to "Series sum", "seq_term" to "Sequences",
        "deriv" to "Derivatives", "limit" to "Limits", "comb" to "Combinations", "perm" to "Permutations",
        "integral" to "Integrals", "det2" to "Determinants", "log" to "Logarithms", "deriv2" to "Second derivative",
    )
    fun unlocked(level: Int) = bands.filter { level >= it.min }.map { it.label }

    private fun sup(n: Int) = n.toString().map { "⁰¹²³⁴⁵⁶⁷⁸⁹"[it - '0'] }.joinToString("")
    private fun sub(n: Int) = n.toString().map { "₀₁₂₃₄₅₆₇₈₉"[it - '0'] }.joinToString("")
    private fun num(n: Int) = n.toString().replace("-", "−")

    fun poly(vararg c: Int): String {
        val s = StringBuilder()
        c.forEachIndexed { i, v ->
            val p = c.size - 1 - i
            if (v == 0) return@forEachIndexed
            val a = abs(v)
            val body = (if (a == 1 && p > 0) "" else "$a") + (if (p >= 1) "x" else "") + (if (p >= 2) sup(p) else "")
            if (s.isEmpty()) s.append(if (v < 0) "−" else "").append(body) else s.append(if (v < 0) " − " else " + ").append(body)
        }
        return s.ifEmpty { "0" }.toString()
    }

    private fun ordinal(n: Int) = "$n" + if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
    private fun q(p: String, a: Int, ms: Double) = Q(p, a.toLong(), ms)
    private fun Double.i() = roundToInt()

    fun generate(topic: String, r: Random, t: Double): Q = when (topic) {
        "add" -> { val hi = (30 + t * 220).i(); val a = r.range(12, hi); val b = r.range(12, hi); q("$a + $b", a + b, 2800 + t * 1800) }
        "sub" -> { val hi = (60 + t * 340).i(); val a = r.range(30, hi); val b = r.range(12, if (t > 0.6) hi else a); q("$a − $b", a - b, 3000 + t * 1800) }
        "mul" -> { val a = r.range(3, (9 + t * 16).i()); val b = r.range(3, (9 + t * 8).i()); q("$a × $b", a * b, 3500 + t * 3500) }
        "div" -> { val b = r.range(3, (9 + t * 7).i()); val x = r.range(3, (12 + t * 20).i()); q("${b * x} ÷ $b", x, 3800 + t * 3000) }
        "mixed" -> {
            val b = r.range(2, (9 + t * 4).i()); val c = r.range(2, (9 + t * 4).i()); val a = r.range(5, (40 + t * 90).i())
            if (r.nextBoolean()) q("$a + $b × $c", a + b * c, 5200 + t * 2500) else q("($a − $b) × $c", (a - b) * c, 5500 + t * 2500)
        }
        "quad_roots" -> {
            val n = (5 + t * 6).i(); val x = r.range(-n, n + 2); var y = x; while (y == x) y = r.range(-n, n + 2)
            q("Larger root of ${poly(1, -(x + y), x * y)} = 0", max(x, y), 9000 + t * 3000)
        }
        "quad_vieta" -> {
            val a = r.range(1, 3); val x = r.range(-7, 9); val y = r.range(-7, 9); val eq = poly(a, -a * (x + y), a * x * y)
            if (r.nextBoolean()) q("Sum of the roots of $eq = 0", x + y, 6500 + t * 2000) else q("Product of the roots of $eq = 0", x * y, 6500 + t * 2000)
        }
        "quad_eval" -> { val a = r.range(1, 3); val b = r.range(-9, 9); val c = r.range(-9, 9); val x = r.range(-4, 5); q("If f(x) = ${poly(a, b, c)}, find f(${num(x)})", a * x * x + b * x + c, 8500 + t * 2500) }
        "quad_disc" -> { val a = r.range(1, 4); val b = r.range(-9, 9); val c = r.range(-9, 9); q("Discriminant of ${poly(a, b, c)}", b * b - 4 * a * c, 8500 + t * 2000) }
        "percent" -> {
            val pct = (if (t < 0.4) listOf(10, 20, 25, 50, 75) else listOf(5, 15, 30, 35, 40, 45, 60, 65, 80, 85, 90, 95, 120)).random(r)
            val base = 20 * r.range(3, (20 + t * 30).i()); q("$pct% of $base", pct * base / 100, 6500 + t * 2500)
        }
        "simul" -> if (t < 0.5) { val x = r.range(3, 12); val y = r.range(1, x - 1); q("x + y = ${x + y} and x − y = ${x - y}. Find x · y", x * y, 11000.0) } else {
            var a1: Int; var b1: Int; var a2: Int; var b2: Int
            do { a1 = r.range(1, 4); b1 = r.range(1, 4); a2 = r.range(1, 4); b2 = -r.range(1, 4) } while (a1 * b2 - a2 * b1 == 0)
            val x = r.range(-4, 8); val y = r.range(-4, 8)
            fun eq(a: Int, b: Int) = "${a}x ${if (b < 0) "−" else "+"} ${abs(b)}y = ${num(a * x + b * y)}"
            q("${eq(a1, b1)} and ${eq(a2, b2)}. Find x + y", x + y, 19000.0)
        }
        "powers" -> when (r.range(0, 2)) {
            0 -> { val e = r.range(6, 12); q("2${sup(e)}", 2.0.pow(e).i(), 5000.0) }
            1 -> { val n = r.range(11, 30); q("√${n * n}", n, 5500.0) }
            else -> { val b = listOf(3, 4, 5, 6).random(r); val e = if (b == 3) r.range(4, 6) else r.range(3, 4); q("$b${sup(e)}", b.toDouble().pow(e).i(), 6500.0) }
        }
        "seq_sum", "seq_term" -> {
            val sum = topic == "seq_sum"
            val a = if (sum) r.range(1, 12) else r.range(-5, 15)
            var d = 0; while (d == 0) d = if (sum) r.range(-4, 9) else r.range(-6, 9)
            val n = if (sum) r.range(8, 20) else r.range(10, 40)
            val shown = (0..2).joinToString(", ") { num(a + it * d) }
            if (sum) q("Sum of the first $n terms of $shown, …", n * (2 * a + (n - 1) * d) / 2, 16000.0)
            else q("${ordinal(n)} term of $shown, …", a + (n - 1) * d, 9500.0)
        }
        "deriv" -> {
            val k = r.range(-3, 4)
            if (t < 0.5) { val a = r.range(1, 5); val b = r.range(-9, 9); val c = r.range(-9, 9); q("d/dx of ${poly(a, b, c)} at x = ${num(k)}", 2 * a * k + b, 11000.0) }
            else { val a = r.range(1, 3); val b = r.range(-5, 5); val c = r.range(-9, 9); val d = r.range(-9, 9); q("d/dx of ${poly(a, b, c, d)} at x = ${num(k)}", 3 * a * k * k + 2 * b * k + c, 15000.0) }
        }
        "limit" -> {
            val a = r.range(2, 9)
            if (r.nextDouble() < 0.6) q("lim (x→$a) of (x² − ${a * a}) / (x − $a)", 2 * a, 11000.0)
            else q("lim (x→$a) of (x³ − ${a * a * a}) / (x − $a)", 3 * a * a, 14000.0)
        }
        "comb" -> { val n = r.range(5, 12); val k = r.range(2, 4); var v = 1L; for (i in 0 until k) v = v * (n - i) / (i + 1); Q("${n}C$k  (ways to choose $k from $n)", v, 12000.0) }
        "perm" -> { val n = r.range(5, 9); val k = r.range(2, 3); var v = 1; for (i in 0 until k) v *= n - i; q("${n}P$k  (ordered arrangements of $k from $n)", v, 9500.0) }
        "integral" -> { val a = r.range(1, 4); val b = r.range(-6, 8); val k = r.range(2, 5); q("∫ from 0 to $k of (${poly(2 * a, b)}) dx", a * k * k + b * k, 15000.0) }
        "det2" -> { val (a, b, c, d) = List(4) { r.range(-6, 9) }; q("det [[${num(a)}, ${num(b)}], [${num(c)}, ${num(d)}]]", a * d - b * c, 10000.0) }
        "log" -> {
            val b = listOf(2, 3, 5, 10).random(r); val k = when (b) { 2 -> r.range(3, 10); 3 -> r.range(2, 6); 5 -> r.range(2, 4); else -> r.range(2, 6) }
            q("log${sub(b)}(${b.toDouble().pow(k).toLong()})", k, 7000.0)
        }
        "deriv2" -> { val a = r.range(1, 3); val b = r.range(-4, 4); val c = r.range(-6, 6); val k = r.range(-3, 3); q("f″(${num(k)}) for f(x) = ${poly(a, b, c, 0, 0)}", 12 * a * k * k + 6 * b * k + 2 * c, 19000.0) }
        else -> error("unknown topic $topic")
    }

    val allTopics get() = bands.flatMap { it.topics }

    /** Half the questions come from the newest unlocked band, the rest from older ones. */
    fun make(r: Random, level: Int): Q {
        val un = bands.filter { level >= it.min }
        val band = if (un.size == 1 || r.nextBoolean()) un.last() else un.dropLast(1).random(r)
        val topic = band.topics.random(r)
        val start = if (band.min == 0) 800 else band.min
        val end = bands.getOrNull(bands.indexOf(band) + 1)?.min ?: (start + 600)
        return generate(topic, r, ((level - start).toDouble() / (end - start)).coerceIn(0.0, 1.0)).copy(topic = topic)
    }

    fun parse(v: Any?): Double? {
        val s = (v?.toString() ?: return null).replace(Regex("[−–—]"), "-").replace(Regex("\\s+"), "")
        return if (Regex("[+-]?\\d{1,12}(\\.\\d{1,6})?").matches(s)) s.toDouble() else null
    }
}

class MathDuel(env: Env, players: List<Player>, private val level: Int) : Game(env, players) {
    private class Open(val i: Int, val q: Questions.Q, val openedAt: Long, val deadline: Long) { var closed = false; var timer: Cancel? = null }
    private val total = 10
    private val lockoutMs = 1500L
    private var qi = -1
    private var open: Open? = null
    private val scores = players.associate { it.id to 0 }.toMutableMap()
    private val time = players.associate { it.id to 0L }.toMutableMap()
    private val locks = mutableMapOf<String, Long>()
    private val log = mutableListOf<TopicResult>()

    override fun init() = mapOf("total" to total, "topics" to Questions.unlocked(level), "lockoutMs" to lockoutMs)
    override fun start() = next()

    private fun decided(): Boolean {
        val s = players.filter { !isForfeited(it.id) }.map { scores.getValue(it.id) }.sortedDescending()
        return s.size >= 2 && s[0] - s[1] > total - (qi + 1)
    }

    private fun next() {
        if (state != State.RUNNING) return
        if (qi + 1 >= total || decided()) return end()
        qi++
        val q = Questions.make(env.rnd, level)
        val now = env.now()
        val limit = (q.baseMs * 2.6).toLong().coerceIn(12000, 45000)
        val o = Open(qi, q, now, now + limit)
        open = o
        env.emit("q", mapOf("i" to qi, "total" to total, "prompt" to q.prompt, "topic" to Questions.labels[q.topic], "deadline" to o.deadline, "scores" to scores.toMap()))
        o.timer = env.after(limit) { if (open === o) close(null) }
        bots.filter { !isForfeited(it.id) }.forEach { botPlan(it, o) }
    }

    override fun handle(pid: String, msg: Data) {
        val o = open ?: return
        if (state != State.RUNNING || msg["type"] != "answer" || o.closed || isForfeited(pid) || pid !in scores) return
        val i = msg["i"]
        if (i != null && (i as Number).toInt() != o.i) return
        val now = env.now()
        if (now < (locks[pid] ?: 0)) return
        val v = Questions.parse(msg["value"]) ?: return
        if (abs(v - o.q.answer) < 1e-6) close(pid)
        else if (msg["live"] != true) { // half-typed numbers are not mistakes
            locks[pid] = now + lockoutMs
            env.emitTo(pid, "wrong", mapOf("i" to o.i, "until" to now + lockoutMs))
            env.emit("opp-wrong", mapOf("id" to pid, "i" to o.i))
        }
    }

    private fun close(winner: String?) {
        val o = open ?: return
        if (o.closed) return
        o.closed = true
        o.timer?.cancel()
        val ms = env.now() - o.openedAt
        if (winner != null) { scores[winner] = scores.getValue(winner) + 1; time[winner] = time.getValue(winner) + ms }
        log += TopicResult(o.q.topic, winner)
        env.emit("q-end", mapOf("i" to o.i, "answer" to o.q.answer, "winner" to winner, "scores" to scores.toMap()))
        env.after(0) { next() }
    }

    private fun botPlan(bot: Player, o: Open) {
        val r = env.rnd
        val diff = (bot.rating - level) / 400.0
        val speed = 2.0.pow(-diff) / bot.form * 1.05
        val t = max(1500.0 + r.range(0, 500), o.q.baseMs * speed * r.logn(0.32)).toLong() +
            o.q.answer.toString().length * r.range(180, 320) + r.range(300, 800)
        if (t > o.deadline - o.openedAt - 400) return
        fun send(v: Long, at: Long) { env.after(at) { handle(bot.id, mapOf("type" to "answer", "i" to o.i, "value" to v)) } }
        if (r.nextDouble() < (0.9 + diff * 0.08).coerceIn(0.6, 0.97)) return send(o.q.answer, t)
        send(o.q.answer + listOf(-2, -1, 1, 2).random(r), t)
        if (r.nextDouble() < 0.65) send(o.q.answer, t + lockoutMs + r.range(900, 2600))
    }

    override fun results(): Pair<List<Ranking>, List<TopicResult>> {
        val cmp = Comparator<Player> { a, b ->
            val sa = scores.getValue(a.id); val sb = scores.getValue(b.id)
            if (sa != sb) sb - sa else if (sa == 0) 0 else time.getValue(a.id).compareTo(time.getValue(b.id))
        }
        return rank(players, { it.id }, cmp).map { (p, rk) -> Ranking(p.id, rk, scores.getValue(p.id)) } to log.toList()
    }
}
