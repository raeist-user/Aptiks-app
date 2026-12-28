package aptiks.server

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import org.bson.Document
import org.mindrot.jbcrypt.BCrypt
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

class ApiError(val status: Int, override val message: String) : RuntimeException(message)

class Auth(private val db: Db, secret: String) {
    private val algorithm = Algorithm.HMAC256(secret)
    private val verifier = JWT.require(algorithm).build()

    private fun token(u: Document) = JWT.create()
        .withClaim("id", u.id()).withClaim("tv", u.int("tokenVersion"))
        .withIssuedAt(Date()).withExpiresAt(Date(System.currentTimeMillis() + 7L * 86_400_000))
        .sign(algorithm)

    private fun session(u: Document) = mapOf("token" to token(u), "user" to u.profile())

    private fun checkRestriction(u: Document) {
        val r = u.get("restriction", Document::class.java) ?: return
        val reason = r.getString("reason")?.let { " Reason: $it" } ?: ""
        if (r.getString("state") == "banned") throw ApiError(403, "This account has been banned.$reason")
        if (r.getString("state") == "suspended" && r.getDate("until")?.after(Date()) == true)
            throw ApiError(403, "This account is suspended.$reason")
    }

    /** Checked on every request, so bans and password changes apply immediately. */
    suspend fun authenticate(token: String?): Document {
        val claims = try { verifier.verify(token ?: "") } catch (e: Exception) { throw ApiError(401, "Please log in again.") }
        val user = db.byId(claims.getClaim("id").asString() ?: "")
        if (user == null || user.getBoolean("isActive") == false) throw ApiError(401, "Please log in again.")
        checkRestriction(user)
        if ((claims.getClaim("tv").asInt() ?: 0) != user.int("tokenVersion")) throw ApiError(401, "Your session has ended. Please log in again.")
        return user
    }

    suspend fun register(username: String, email: String, password: String, acceptTerms: Boolean): Map<String, Any?> {
        if (!acceptTerms) throw ApiError(400, "You must confirm you are at least 13 and accept the Terms and Privacy Policy")
        if (!Regex("[A-Za-z0-9_]{3,20}").matches(username)) throw ApiError(400, "Username must be 3-20 letters, numbers or underscores")
        if (!Regex("\\S+@\\S+\\.\\S+").matches(email)) throw ApiError(400, "Please provide a valid email")
        if (password.length < 6) throw ApiError(400, "Password must be at least 6 characters")
        if (db.byUsername(username) != null) throw ApiError(409, "That username is already taken")
        if (db.byEmail(email) != null) throw ApiError(409, "An account with that email already exists")
        val user = try {
            db.create(username, email.lowercase(), BCrypt.hashpw(password, BCrypt.gensalt(10)))
        } catch (e: com.mongodb.MongoWriteException) {
            if (e.error.code == 11000) throw ApiError(409, "That username or email is already taken") else throw e
        }
        return session(user)
    }

    suspend fun login(identifier: String, password: String): Map<String, Any?> {
        val user = db.byEmail(identifier) ?: db.byUsername(identifier) ?: throw ApiError(401, "Invalid credentials")
        if (user.getDate("lockUntil")?.after(Date()) == true) throw ApiError(429, "Too many failed attempts. Try again later.")
        if (!BCrypt.checkpw(password, user.getString("password"))) {
            db.failedLogin(user)
            throw ApiError(401, "Invalid credentials")
        }
        if (user.getBoolean("isActive") == false) throw ApiError(403, "Account is deactivated")
        db.resetFailedLogins(user)
        checkRestriction(user)
        return session(user)
    }
}

class RateLimiter(private val max: Int, private val windowMs: Long) {
    private val hits = ConcurrentHashMap<String, Pair<Long, Int>>()
    fun check(key: String) {
        val now = System.currentTimeMillis()
        if (hits.size > 10_000) hits.entries.removeIf { now - it.value.first > windowMs }
        val (_, count) = hits.compute(key) { _, v -> if (v == null || now - v.first > windowMs) now to 1 else v.first to v.second + 1 }!!
        if (count > max) throw ApiError(429, "Too many attempts. Please try again later.")
    }
}
