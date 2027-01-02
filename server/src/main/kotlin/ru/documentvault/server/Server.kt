package ru.documentvault.server

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.javalin.Javalin
import io.javalin.http.BadRequestResponse
import io.javalin.http.ConflictResponse
import io.javalin.http.Context
import io.javalin.http.ContentTooLargeResponse
import io.javalin.http.NotFoundResponse
import io.javalin.http.UnauthorizedResponse
import io.javalin.http.TooManyRequestsResponse
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.nio.file.Path
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val MAX_BODY = 16L * 1024 * 1024
private val json = ObjectMapper()
private val base64 = Base64.getEncoder()
private val decoder = Base64.getDecoder()
private val random = SecureRandom()
private val passwordEncoder = BCryptPasswordEncoder(12)
private val placeholderPasswordHash = passwordEncoder.encode("not-a-real-password")

/** Local development server; deploy only after adding HTTPS and operational safeguards. */
class VaultServer(database: Path, private val maxDocuments: Int = 1_000, private val maxStorageBytes: Long = 256L * 1024 * 1024, private val trustLoopbackProxy: Boolean = false) {
    private val jdbcUrl = "jdbc:sqlite:${database.toAbsolutePath()}"
    private val loginLimiter = LoginLimiter()
    private val registrationLimiter = LoginLimiter(maxAttempts = 10, windowSeconds = 3600)

    init {
        connection().use { db ->
            db.createStatement().use { sql ->
                sql.executeUpdate("CREATE TABLE IF NOT EXISTS accounts (id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, password_hash TEXT NOT NULL, recovery_salt BLOB NOT NULL, wrapped_key BLOB NOT NULL)")
                sql.executeUpdate("CREATE TABLE IF NOT EXISTS sessions (token_hash BLOB PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, expires_at INTEGER NOT NULL)")
                sql.executeUpdate("CREATE INDEX IF NOT EXISTS sessions_expiry ON sessions(expires_at)")
                sql.executeUpdate("CREATE TABLE IF NOT EXISTS documents (id TEXT PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, ciphertext BLOB NOT NULL, created_at INTEGER NOT NULL)")
                Trash.initialize(sql)
                sql.executeUpdate("CREATE TABLE IF NOT EXISTS document_metadata (document_id TEXT PRIMARY KEY REFERENCES documents(id) ON DELETE CASCADE, ciphertext BLOB NOT NULL)")
            }
        }
    }

    private fun connection(): Connection = DriverManager.getConnection(jdbcUrl).also {
        it.createStatement().use { statement ->
            statement.execute("PRAGMA foreign_keys = ON")
            statement.execute("PRAGMA busy_timeout = 5000")
        }
    }

    // Serialize quota checks and writes across connections and server processes sharing this database.
    private fun <T> quotaWrite(user: String, write: (Connection) -> T): T = connection().use { db ->
        db.createStatement().use { it.execute("BEGIN IMMEDIATE") }
        try {
            val result = write(db)
            db.prepareStatement("""
                SELECT COUNT(*), COALESCE(SUM(LENGTH(d.ciphertext) + COALESCE(LENGTH(m.ciphertext), 0)), 0)
                FROM documents d LEFT JOIN document_metadata m ON m.document_id = d.id WHERE d.account_id = ?
            """.trimIndent()).use { statement ->
                statement.setString(1, user)
                statement.executeQuery().use { row ->
                    row.next()
                    if (row.getLong(1) > maxDocuments || row.getLong(2) > maxStorageBytes) {
                        throw ContentTooLargeResponse("Account storage quota exceeded")
                    }
                }
            }
            db.createStatement().use { it.execute("COMMIT") }
            result
        } catch (error: Throwable) {
            try { db.createStatement().use { it.execute("ROLLBACK") } } catch (rollbackError: Exception) { error.addSuppressed(rollbackError) }
            throw error
        }
    }

    fun expireTrash() = connection().use { Trash.expire(it) }

    fun app(): Javalin = Javalin.create { config ->
        config.http.maxRequestSize = MAX_BODY
        config.routes.apply {
            get("/health") { it.result("ok") }
            post("/v1/accounts") { register(it) }
            post("/v1/sessions") { login(it) }
            delete("/v1/sessions/current") { logout(it) }
            get("/v1/vault") { vault(it) }
            post("/v1/metadata-sync") { syncMetadata(it) }
            get("/v1/documents") { listDocuments(it) }
            post("/v1/documents") { upload(it) }
            get("/v1/documents/{id}") { download(it) }
            get("/v1/documents/{id}/metadata") { metadata(it) }
            put("/v1/documents/{id}/metadata") { saveMetadata(it) }
            get("/v1/trash") { ctx ->
                val user = accountId(ctx)
                val entries = connection().use { Trash.list(it, user) }
                ctx.header("Cache-Control", "no-store").contentType("application/json").result(json.writeValueAsString(entries))
            }
            get("/v1/trash/{id}/metadata") { ctx ->
                val user = accountId(ctx)
                val data = connection().use { Trash.metadata(it, user, ctx.pathParam("id")) }
                ctx.header("Cache-Control", "no-store").contentType("application/octet-stream").result(data)
            }
            post("/v1/trash/{id}") { deleteDocument(it) }
            post("/v1/trash/{id}/restore") { ctx ->
                val user = accountId(ctx)
                quotaWrite(user) { Trash.restore(it, user, ctx.pathParam("id")) }
                ctx.status(204)
            }
            delete("/v1/documents/{id}") { deleteDocument(it) }
        }
    }

    private fun readJson(ctx: Context): JsonNode = try {
        json.readTree(ctx.body()) ?: throw BadRequestResponse("Invalid JSON")
    } catch (_: com.fasterxml.jackson.core.JsonProcessingException) {
        throw BadRequestResponse("Invalid JSON")
    }

    private fun field(body: JsonNode, name: String, max: Int): String {
        val node = body.get(name)
        if (node == null || !node.isTextual || node.textValue().length !in 1..max) throw BadRequestResponse("Invalid $name")
        return node.textValue()
    }

    private fun decode(value: String, name: String): ByteArray = try {
        decoder.decode(value)
    } catch (_: IllegalArgumentException) { throw BadRequestResponse("Invalid $name") }

    private fun validateUsername(value: String): String {
        if (!value.matches(Regex("[a-zA-Z0-9_.-]{3,40}"))) throw BadRequestResponse("Invalid username")
        return value.lowercase(java.util.Locale.ROOT)
    }

    private fun validatePassword(value: String) {
        if (value.length < 12 || value.toByteArray(Charsets.UTF_8).size > 72) throw BadRequestResponse("Password must be at least 12 characters and at most 72 UTF-8 bytes")
    }

    private fun register(ctx: Context) {
        if (!registrationLimiter.allow(limiterAddress(ctx.ip(), ctx.header("X-Real-IP"), trustLoopbackProxy))) throw TooManyRequestsResponse("Too many registration attempts; try again later")
        val body = readJson(ctx)
        val username = validateUsername(field(body, "username", 40))
        val password = field(body, "password", 72).also(::validatePassword)
        val salt = decode(field(body, "recoverySalt", 64), "recoverySalt")
        val wrappedKey = decode(field(body, "wrappedKey", 256), "wrappedKey")
        if (salt.size != 16 || wrappedKey.size != 61 || wrappedKey[0] != 1.toByte()) throw BadRequestResponse("Invalid recovery envelope")
        val accountId = UUID.randomUUID().toString()
        val hash = passwordEncoder.encode(password)
        connection().use { db ->
            try {
                db.prepareStatement("INSERT INTO accounts (id, username, password_hash, recovery_salt, wrapped_key) VALUES (?, ?, ?, ?, ?)").use { s ->
                    s.setString(1, accountId); s.setString(2, username); s.setString(3, hash); s.setBytes(4, salt); s.setBytes(5, wrappedKey); s.executeUpdate()
                }
            } catch (e: java.sql.SQLException) {
                if (e.errorCode == 19) throw ConflictResponse("Account already exists") else throw e
            }
        }
        ctx.status(201).contentType("application/json").result(json.writeValueAsString(mapOf("id" to accountId)))
    }

    private fun login(ctx: Context) {
        if (!loginLimiter.allow(limiterAddress(ctx.ip(), ctx.header("X-Real-IP"), trustLoopbackProxy))) throw TooManyRequestsResponse("Too many login attempts; try again later")
        val body = readJson(ctx)
        val username = validateUsername(field(body, "username", 40))
        val password = field(body, "password", 72)
        if (password.toByteArray(Charsets.UTF_8).size > 72) throw UnauthorizedResponse("Invalid credentials")
        val account = connection().use { db ->
            db.prepareStatement("SELECT id, password_hash FROM accounts WHERE username = ?").use { s ->
                s.setString(1, username)
                s.executeQuery().use { r -> if (r.next()) r.getString(1) to r.getString(2) else null }
            }
        }
        val matches = passwordEncoder.matches(password, account?.second ?: placeholderPasswordHash)
        if (account == null || !matches) throw UnauthorizedResponse("Invalid credentials")
        val token = ByteArray(32).also(random::nextBytes)
        val now = Instant.now().epochSecond
        val expires = now + 30L * 24 * 60 * 60
        connection().use { db ->
            db.prepareStatement("DELETE FROM sessions WHERE expires_at <= ?").use { s ->
                s.setLong(1, now); s.executeUpdate()
            }
            db.prepareStatement("INSERT INTO sessions (token_hash, account_id, expires_at) VALUES (?, ?, ?)").use { s ->
                s.setBytes(1, sha256(token)); s.setString(2, account.first); s.setLong(3, expires); s.executeUpdate()
            }
        }
        ctx.header("Cache-Control", "no-store").contentType("application/json").result(json.writeValueAsString(mapOf("token" to Base64.getUrlEncoder().withoutPadding().encodeToString(token), "expiresAt" to expires)))
    }

    private fun token(ctx: Context): ByteArray {
        val auth = ctx.header("Authorization") ?: throw UnauthorizedResponse("Authentication required")
        if (!auth.startsWith("Bearer ")) throw UnauthorizedResponse("Authentication required")
        return try { Base64.getUrlDecoder().decode(auth.substring(7)).also { if (it.size != 32) throw UnauthorizedResponse("Invalid session") } }
        catch (_: IllegalArgumentException) { throw UnauthorizedResponse("Invalid session") }
    }

    private fun sha256(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value)

    private fun accountId(ctx: Context): String {
        val tokenHash = sha256(token(ctx))
        return connection().use { db ->
            db.prepareStatement("SELECT account_id FROM sessions WHERE token_hash = ? AND expires_at > ?").use { s ->
                s.setBytes(1, tokenHash); s.setLong(2, Instant.now().epochSecond)
                s.executeQuery().use { r -> if (r.next()) r.getString(1) else throw UnauthorizedResponse("Invalid session") }
            }
        }
    }

    private fun logout(ctx: Context) {
        val hash = sha256(token(ctx))
        connection().use { db -> db.prepareStatement("DELETE FROM sessions WHERE token_hash = ?").use { s -> s.setBytes(1, hash); s.executeUpdate() } }
        ctx.status(204)
    }

    private fun vault(ctx: Context) {
        val user = accountId(ctx)
        connection().use { db -> db.prepareStatement("SELECT recovery_salt, wrapped_key FROM accounts WHERE id = ?").use { s ->
            s.setString(1, user); s.executeQuery().use { r ->
                if (!r.next()) throw UnauthorizedResponse("Invalid session")
                ctx.header("Cache-Control", "no-store").contentType("application/json").result(json.writeValueAsString(mapOf("recoverySalt" to base64.encodeToString(r.getBytes(1)), "wrappedKey" to base64.encodeToString(r.getBytes(2)))))
            }
        } }
    }

    private fun syncMetadata(ctx: Context) {
        val user = accountId(ctx)
        val body = ctx.bodyAsBytes()
        if (body.size > 512 * 1024) throw BadRequestResponse("Invalid inventory")
        val known = body.toString(Charsets.US_ASCII).lineSequence().filter { it.length == 80 }.toHashSet()
        val hash = MessageDigest.getInstance("SHA-256")
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val buffer = java.io.ByteArrayOutputStream()
        val sql = """SELECT d.id, m.ciphertext FROM documents d LEFT JOIN document_metadata m
            ON m.document_id = d.id WHERE d.account_id = ? ORDER BY d.created_at DESC, d.id"""
        java.io.DataOutputStream(buffer).use { out ->
            connection().use { db -> db.prepareStatement(sql).use { s ->
                s.setString(1, user)
                s.executeQuery().use { r ->
                    while (r.next()) {
                        val id = r.getString(1)
                        out.writeUTF(id)
                        val bytes = r.getBytes(2)
                        when {
                            bytes == null -> out.writeInt(0)
                            "$id:${encoder.encodeToString(hash.digest(bytes))}" in known -> out.writeInt(-1)
                            buffer.size() + bytes.size > 4 * 1024 * 1024 -> out.writeInt(-2)
                            else -> { out.writeInt(bytes.size); out.write(bytes) }
                        }
                    }
                }
            } }
            out.writeUTF("")
        }
        ctx.header("Cache-Control", "no-store").contentType("application/octet-stream").result(buffer.toByteArray())
    }

    private fun listDocuments(ctx: Context) {
        val user = accountId(ctx)
        val documents = mutableListOf<Map<String, Any>>()
        connection().use { db -> db.prepareStatement("SELECT d.id, d.created_at, hex(substr(m.ciphertext, 1, 13)) FROM documents d LEFT JOIN document_metadata m ON m.document_id = d.id WHERE d.account_id = ? ORDER BY d.created_at DESC, d.id").use { s ->
            s.setString(1, user); s.executeQuery().use { r -> while (r.next()) documents.add(mapOf("id" to r.getString(1), "createdAt" to r.getLong(2), "revision" to r.getString(3))) }
        } }
        ctx.header("Cache-Control", "no-store").contentType("application/json").result(json.writeValueAsString(documents))
    }

    private fun upload(ctx: Context) {
        val user = accountId(ctx)
        val id = try { UUID.fromString(ctx.header("X-Document-Id")).toString() } catch (_: Exception) { throw BadRequestResponse("A UUID X-Document-Id is required") }
        val data = ctx.bodyAsBytes()
        if (data.size < 29 || data.size.toLong() > MAX_BODY || data[0] != 1.toByte()) throw BadRequestResponse("Invalid encrypted envelope")
        quotaWrite(user) { db ->
            try { db.prepareStatement("INSERT INTO documents (id, account_id, ciphertext, created_at) VALUES (?, ?, ?, ?)").use { s ->
                s.setString(1, id); s.setString(2, user); s.setBytes(3, data); s.setLong(4, Instant.now().epochSecond); s.executeUpdate()
            } } catch (e: java.sql.SQLException) { if (e.errorCode == 19) throw ConflictResponse("Document already exists") else throw e }
        }
        ctx.status(201).contentType("application/json").result(json.writeValueAsString(mapOf("id" to id)))
    }

    private fun download(ctx: Context) {
        val user = accountId(ctx)
        connection().use { db -> db.prepareStatement("SELECT ciphertext FROM documents WHERE id = ? AND account_id = ?").use { s ->
            s.setString(1, ctx.pathParam("id")); s.setString(2, user); s.executeQuery().use { r ->
                if (!r.next()) throw NotFoundResponse("Document not found")
                ctx.header("Cache-Control", "no-store").contentType("application/octet-stream").result(r.getBytes(1))
            }
        } }
    }

    private fun deleteDocument(ctx: Context) {
        val user = accountId(ctx)
        quotaWrite(user) { Trash.move(it, user, ctx.pathParam("id"), maxDocuments, maxStorageBytes) }
        ctx.status(204)
    }
    private fun metadata(ctx: Context) {
        val user = accountId(ctx)
        connection().use { db -> db.prepareStatement("SELECT m.ciphertext FROM document_metadata m JOIN documents d ON d.id = m.document_id WHERE d.id = ? AND d.account_id = ?").use { s ->
            s.setString(1, ctx.pathParam("id")); s.setString(2, user); s.executeQuery().use { r ->
                if (!r.next()) throw NotFoundResponse("Metadata not found")
                ctx.header("Cache-Control", "no-store").contentType("application/octet-stream").result(r.getBytes(1))
            }
        } }
    }
    private fun saveMetadata(ctx: Context) {
        val user = accountId(ctx)
        val id = ctx.pathParam("id")
        val data = ctx.bodyAsBytes()
        if (data.size !in 29..(1024 * 1024) || data[0] != 1.toByte()) throw BadRequestResponse("Invalid encrypted metadata")
        quotaWrite(user) { db ->
            ctx.header("If-Match")?.let { expected ->
                db.prepareStatement("SELECT hex(substr(m.ciphertext,1,13)) FROM documents d LEFT JOIN document_metadata m ON d.id=m.document_id WHERE d.id=? AND d.account_id=?").use { q ->
                    q.setString(1, id); q.setString(2, user)
                    q.executeQuery().use { row ->
                        if (!row.next()) throw NotFoundResponse("Document not found")
                        if (expected != "\"${row.getString(1)}\"") throw io.javalin.http.HttpResponseException(412, "Metadata changed")
                    }
                }
            }
            db.prepareStatement("""INSERT INTO document_metadata (document_id, ciphertext)
                SELECT id, ? FROM documents WHERE id = ? AND account_id = ?
                ON CONFLICT(document_id) DO UPDATE SET ciphertext=excluded.ciphertext""").use { s ->
                s.setBytes(1, data); s.setString(2, id); s.setString(3, user)
                if (s.executeUpdate() == 0) throw NotFoundResponse("Document not found")
            }
        }
        ctx.status(204)
    }
}

fun main() {
    val database = Path.of(System.getenv("VAULT_DATABASE") ?: "documentvault.db")
    val port = System.getenv("VAULT_PORT")?.toInt() ?: 7070
    // The default is local-only. Container deployments can bind to an isolated network behind TLS.
    val host = System.getenv("VAULT_BIND") ?: "127.0.0.1"
    val trustLoopbackProxy = System.getenv("VAULT_TRUST_LOOPBACK_PROXY") == "true"
    require(!trustLoopbackProxy || host in setOf("127.0.0.1", "::1")) { "Trusted proxy mode requires a loopback bind" }
    val server = VaultServer(database, trustLoopbackProxy = trustLoopbackProxy)
    server.app().start(host, port)
    java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "vault-trash-expiry").apply { isDaemon = true }
    }.scheduleWithFixedDelay({
        runCatching { server.expireTrash() }.onFailure { System.err.println("Trash cleanup failed: " + it.javaClass.simpleName) }
    }, 0, 1, java.util.concurrent.TimeUnit.HOURS)
}

/** Only a proxy on the same host may supply one numeric client address. */
internal fun limiterAddress(peer: String, forwarded: String?, trustLoopbackProxy: Boolean): String {
    if (!trustLoopbackProxy || peer !in setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1") || forwarded == null || forwarded.length > 45) return peer
    val ipv4 = forwarded.matches(Regex("\\d{1,3}(?:\\.\\d{1,3}){3}"))
    val ipv6 = ':' in forwarded && forwarded.matches(Regex("[0-9a-fA-F:.]+"))
    if (!ipv4 && !ipv6) return peer
    return try { InetAddress.getByName(forwarded).hostAddress } catch (_: java.net.UnknownHostException) { peer }
}

/** Per-process IP limit. A public deployment also needs an edge rate limiter. */
internal class LoginLimiter(private val maxAttempts: Int = 5, private val windowSeconds: Long = 600, private val maxEntries: Int = 10_000) {
    private val entries = LinkedHashMap<String, MutableList<Long>>(16, 0.75f, true)
    @Synchronized fun allow(ip: String, now: Long = Instant.now().epochSecond): Boolean {
        val attempts = entries.getOrPut(ip) { mutableListOf() }
        attempts.removeAll { it <= now - windowSeconds }
        if (attempts.size >= maxAttempts) return false
        attempts.add(now)
        while (entries.size > maxEntries) entries.remove(entries.entries.first().key)
        return true
    }
}
