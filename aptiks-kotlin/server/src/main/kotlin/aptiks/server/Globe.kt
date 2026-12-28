// The Guess Country globe: an orthographic projection with the chosen country in the middle.
package aptiks.server

import aptiks.engine.Res
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

object Globe {
    private const val D = 550.0
    private const val R = D / 2

    private class Point(val lon: Double, val lat: Double)
    private val shapes: List<Pair<String, List<List<Point>>>> by lazy {
        Res.lines("shapes.txt").map { line ->
            val parts = line.split(';')
            parts[0] to parts.drop(1).map { ring ->
                ring.split(' ').map { val (x, y) = it.split(','); Point(Math.toRadians(x.toDouble()), Math.toRadians(y.toDouble())) }
            }
        }
    }
    private val cache = ConcurrentHashMap<String, String>()

    /** Middle of the biggest piece, so France or the USA centre on the mainland. */
    private fun centre(rings: List<List<Point>>): Point {
        val ring = rings.maxBy { r -> (r.maxOf { it.lon } - r.minOf { it.lon }) * (r.maxOf { it.lat } - r.minOf { it.lat }) }
        var x = 0.0; var y = 0.0; var z = 0.0
        for (p in ring) { x += cos(p.lat) * cos(p.lon); y += cos(p.lat) * sin(p.lon); z += sin(p.lat) }
        return Point(atan2(y, x), atan2(z, hypot(x, y)))
    }

    private fun path(ring: List<Point>, c: Point): String {
        var visible = false
        val pts = ring.map { p ->
            val dl = p.lon - c.lon
            var x = cos(p.lat) * sin(dl)
            var y = cos(c.lat) * sin(p.lat) - sin(c.lat) * cos(p.lat) * cos(dl)
            val front = sin(c.lat) * sin(p.lat) + cos(c.lat) * cos(p.lat) * cos(dl) >= 0
            if (front) visible = true
            else { val n = hypot(x, y).coerceAtLeast(1e-9); x /= n; y /= n } // hidden points sit on the rim
            "%.1f,%.1f".format(java.util.Locale.US, R + x * R, R - y * R)
        }
        return if (visible) "M" + pts.joinToString("L") + "Z" else ""
    }

    fun svg(code: String): String? {
        val chosen = shapes.filter { it.first == code }.flatMap { it.second }
        if (chosen.isEmpty()) return null
        return cache.getOrPut(code) {
            val c = centre(chosen)
            val land = shapes.filter { it.first != code }.flatMap { it.second }.joinToString("") { path(it, c) }
            val mine = chosen.joinToString("") { path(it, c) }
            val span = chosen.maxOf { r -> max(r.maxOf { it.lon } - r.minOf { it.lon }, r.maxOf { it.lat } - r.minOf { it.lat }) }
            val ring = if (span < 0.05) """<circle cx="$R" cy="$R" r="16" fill="none" stroke="#E2B714" stroke-width="2.5"/>""" else ""
            """<svg xmlns="http://www.w3.org/2000/svg" width="550" height="550" viewBox="0 0 550 550">
<circle cx="$R" cy="$R" r="$R" fill="#2E2E2E" stroke="#9A9A9A" stroke-width="1.5"/>
<path d="$land" fill="#7A7A7A" stroke="#2E2E2E" stroke-width="0.5"/>
<path d="$mine" fill="#E2B714" stroke="#FFF0A0" stroke-width="0.8"/>
$ring</svg>"""
        }
    }
}
