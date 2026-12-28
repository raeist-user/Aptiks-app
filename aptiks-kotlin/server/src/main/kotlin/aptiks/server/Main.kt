package aptiks.server

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Set the $name environment variable")

private suspend fun ApplicationCall.json(body: Any?, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(toJson(body).toString(), ContentType.Application.Json, status)

private suspend fun ApplicationCall.body(): JsonObject {
    if ((request.contentLength() ?: 0) > 10_000) throw ApiError(413, "Request too large")
    return runCatching { Json.parseToJsonElement(receiveText()).jsonObject }.getOrElse { throw ApiError(400, "Invalid request") }
}

// Render sits behind a proxy; the last X-Forwarded-For entry is the one the proxy added.
private fun ApplicationCall.ip() = request.headers["X-Forwarded-For"]?.substringAfterLast(',')?.trim() ?: request.local.remoteHost
private fun ApplicationCall.bearer() = request.headers["Authorization"]?.removePrefix("Bearer ")

fun main() {
    val db = Db(env("MONGO_URI"))
    val auth = Auth(db, env("JWT_SECRET"))
    val games = GameServer(db, auth)
    val logins = RateLimiter(10, 15 * 60_000)
    val signups = RateLimiter(10, 60 * 60_000)

    embeddedServer(Netty, port = System.getenv("PORT")?.toInt() ?: 8080) {
        install(WebSockets) { pingPeriodMillis = 20_000; timeoutMillis = 30_000; maxFrameSize = 16_384 }
        install(StatusPages) {
            exception<ApiError> { call, e -> call.json(mapOf("message" to e.message), HttpStatusCode.fromValue(e.status)) }
            exception<Throwable> { call, e ->
                e.printStackTrace()
                call.json(mapOf("message" to "Server error"), HttpStatusCode.InternalServerError)
            }
        }
        launch { runCatching { db.ensureIndexes() }.onFailure { it.printStackTrace() } }
        routing {
            get("/api/health") { call.json(mapOf("status" to "ok")) }
            post("/api/auth/register") {
                signups.check(call.ip())
                val b = call.body()
                val accepted = (b["acceptTerms"] as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull == true } == true
                call.json(auth.register(b.str("username")?.trim().orEmpty(), b.str("email")?.trim().orEmpty(), b.str("password").orEmpty(), accepted), HttpStatusCode.Created)
            }
            post("/api/auth/login") {
                logins.check(call.ip())
                val b = call.body()
                call.json(auth.login(b.str("emailOrUsername")?.trim().orEmpty(), b.str("password").orEmpty()))
            }
            get("/api/auth/me") { call.json(mapOf("user" to auth.authenticate(call.bearer()).profile())) }
            get("/api/users/leaderboard") {
                auth.authenticate(call.bearer())
                call.json(mapOf("players" to db.leaderboard().map {
                    mapOf("id" to it.id(), "username" to it.getString("username"), "rating" to it.int("rating"))
                }))
            }
            get("/api/maps/country/{code}") {
                val code = call.parameters["code"].orEmpty().removeSuffix(".svg").uppercase()
                val svg = Globe.svg(code) ?: throw ApiError(404, "No map")
                call.response.header("Cache-Control", "public, max-age=604800, immutable")
                call.respondText(svg, ContentType.Image.SVG)
            }
            webSocket("/ws") {
                val token = call.bearer().orEmpty()
                val user = try { auth.authenticate(token) } catch (e: ApiError) {
                    return@webSocket close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, e.message))
                }
                val out = Channel<String>(1024)
                val writer = launch {
                    for (text in out) send(Frame.Text(text))
                    close(CloseReason(4000, "Signed in somewhere else"))
                }
                games.connect(user.id(), out)
                try {
                    for (frame in incoming) if (frame is Frame.Text) games.receive(user.id(), token, frame.readText())
                } finally {
                    games.disconnect(user.id(), out)
                    writer.cancel()
                }
            }
        }
    }.start(wait = true)
}
