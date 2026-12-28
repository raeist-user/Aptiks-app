// Same database and field names as the Node (Mongoose) server, so existing accounts keep working.
package aptiks.server

import aptiks.engine.Player
import aptiks.engine.Settlement
import com.mongodb.client.model.*
import com.mongodb.kotlin.client.coroutine.MongoClient
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.bson.Document
import org.bson.types.ObjectId
import java.util.Date

const val TERMS_VERSION = "2026-09-24"

class Db(uri: String) {
    private val db = MongoClient.create(uri).getDatabase(com.mongodb.ConnectionString(uri).database ?: "test")
    private val users = db.getCollection<Document>("users")
    private val history = db.getCollection<Document>("matchhistories")
    private val ignoreCase = Collation.builder().locale("en").collationStrength(CollationStrength.SECONDARY).build()

    suspend fun ensureIndexes() {
        users.createIndex(Indexes.ascending("username"), IndexOptions().unique(true).collation(ignoreCase))
        users.createIndex(Indexes.ascending("email"), IndexOptions().unique(true))
    }

    suspend fun byId(id: String): Document? =
        if (ObjectId.isValid(id)) users.find(Filters.eq("_id", ObjectId(id))).firstOrNull() else null

    suspend fun byEmail(email: String) = users.find(Filters.eq("email", email.lowercase())).firstOrNull()
    suspend fun byUsername(name: String) = users.find(Filters.eq("username", name)).collation(ignoreCase).firstOrNull()

    suspend fun create(username: String, email: String, hash: String): Document {
        val now = Date()
        val doc = Document("_id", ObjectId())
            .append("username", username).append("email", email).append("password", hash)
            .append("displayName", username).append("avatarUrl", "").append("bio", "").append("location", "")
            .append("role", "player").append("restriction", Document("state", "none")).append("tokenVersion", 0)
            .append("termsAcceptedAt", now).append("termsVersion", TERMS_VERSION).append("ageConfirmed", true)
            .append("rating", 1000).append("matchesPlayed", 0).append("wins", 0).append("losses", 0).append("draws", 0)
            .append("totalCorrectAnswers", 0).append("totalQuestionsAnswered", 0).append("categoryStats", Document())
            .append("failedLoginAttempts", 0).append("isActive", true)
            .append("createdAt", now).append("updatedAt", now).append("__v", 0)
        users.insertOne(doc)
        return doc
    }

    /** Five wrong passwords lock the account for 15 minutes. */
    suspend fun failedLogin(user: Document) {
        val expired = user.getDate("lockUntil")?.before(Date()) == true
        val tries = if (expired) 1 else user.int("failedLoginAttempts") + 1
        val changes = mutableListOf(Updates.set("failedLoginAttempts", tries))
        if (tries >= 5) changes += Updates.set("lockUntil", Date(System.currentTimeMillis() + 15 * 60_000))
        else if (expired) changes += Updates.unset("lockUntil")
        users.updateOne(Filters.eq("_id", user.getObjectId("_id")), Updates.combine(changes))
    }

    suspend fun resetFailedLogins(user: Document) {
        users.updateOne(Filters.eq("_id", user.getObjectId("_id")), Updates.combine(Updates.set("failedLoginAttempts", 0), Updates.unset("lockUntil")))
    }

    private val visible = Filters.and(Filters.eq("isActive", true), Filters.ne("restriction.state", "banned"))
    suspend fun leaderboard(): List<Document> =
        users.find(visible).sort(Sorts.orderBy(Sorts.descending("rating"), Sorts.ascending("_id"))).limit(50).toList()

    suspend fun settle(s: Settlement) {
        val best = s.rankings.minOf { it.rank }
        val byId = s.players.associateBy { it.id }
        for (r in s.rankings) {
            val p = byId.getValue(r.id)
            if (p.isBot) continue
            val draw = s.rankings.count { it.rank == r.rank } > 1
            val win = r.rank == best && !draw
            val inc = mutableListOf(
                Updates.inc("rating", s.deltas[r.id] ?: 0), Updates.inc("matchesPlayed", 1),
                Updates.inc("wins", if (win) 1 else 0), Updates.inc("losses", if (!win && !draw) 1 else 0), Updates.inc("draws", if (draw) 1 else 0),
            )
            if (s.topics.isNotEmpty()) {
                for ((topic, qs) in s.topics.groupBy { it.topic }) {
                    inc += Updates.inc("categoryStats.$topic.correct", qs.count { it.winner == r.id })
                    inc += Updates.inc("categoryStats.$topic.total", qs.size)
                }
                inc += Updates.inc("totalCorrectAnswers", s.topics.count { it.winner == r.id })
                inc += Updates.inc("totalQuestionsAnswered", s.topics.size)
            }
            users.updateOne(Filters.eq("_id", ObjectId(r.id)), Updates.combine(inc))
        }
        val entries = s.rankings.map { r ->
            val p = byId.getValue(r.id)
            Document("isBot", p.isBot).append("username", p.username).append("rank", r.rank).append("score", r.score)
                .append("ratingBefore", p.rating).append("ratingDelta", s.deltas[r.id] ?: 0)
                .also { if (!p.isBot) it.append("user", ObjectId(p.id)) }
        }
        history.insertOne(
            Document("gameId", s.gameId).append("players", entries)
                .append("startedAt", Date(s.startedAt)).append("endedAt", Date()).append("aborted", false)
        )
    }
}

fun Document.int(key: String) = (get(key) as? Number)?.toInt() ?: 0
fun Document.id(): String = getObjectId("_id").toHexString()

fun Document.toPlayer() = Player(
    id(), getString("username"), getString("displayName")?.ifBlank { null } ?: getString("username"),
    int("rating"), int("matchesPlayed"),
)

/** The owner's own view. Built as an allowlist, so private fields can't leak. */
fun Document.profile(): Map<String, Any?> = mapOf(
    "id" to id(), "username" to getString("username"), "displayName" to getString("displayName"),
    "rating" to int("rating"), "matchesPlayed" to int("matchesPlayed"),
    "wins" to int("wins"), "losses" to int("losses"), "draws" to int("draws"),
)
