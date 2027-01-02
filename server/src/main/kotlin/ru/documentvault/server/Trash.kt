package ru.documentvault.server

import io.javalin.http.ConflictResponse
import io.javalin.http.ContentTooLargeResponse
import io.javalin.http.NotFoundResponse
import java.sql.Connection
import java.sql.Statement

/** Writes run inside the same BEGIN IMMEDIATE transaction as the account quota check. */
internal object Trash {
    private const val NOW = "CAST(strftime('%s','now') AS INTEGER)"
    fun initialize(sql: Statement) {
        sql.executeUpdate("""CREATE TABLE IF NOT EXISTS trash (
            id TEXT NOT NULL, account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
            ciphertext BLOB NOT NULL, metadata BLOB, created_at INTEGER NOT NULL,
            expires_at INTEGER NOT NULL, PRIMARY KEY(account_id,id))""")
        sql.executeUpdate("CREATE INDEX IF NOT EXISTS trash_expiry ON trash(expires_at)")
    }

    fun expire(db: Connection) = db.createStatement().use { it.executeUpdate("DELETE FROM trash WHERE expires_at <= $NOW") }

    private fun change(db: Connection, sql: String, user: String, id: String): Int =
        db.prepareStatement(sql).use { q ->
            q.setString(1, user); q.setString(2, id); q.executeUpdate()
        }

    fun move(db: Connection, user: String, id: String, count: Int, bytes: Long) {
        expire(db)
        val moved = change(db, """INSERT OR IGNORE INTO trash
            SELECT d.id,d.account_id,d.ciphertext,m.ciphertext,d.created_at,$NOW + 2592000
            FROM documents d LEFT JOIN document_metadata m ON m.document_id=d.id
            WHERE d.account_id=? AND d.id=?""", user, id)
        if (moved != 1) throw NotFoundResponse("Document not found")
        db.prepareStatement("SELECT count(*),sum(length(ciphertext)+coalesce(length(metadata),0)) FROM trash WHERE account_id=?").use { q ->
            q.setString(1, user)
            q.executeQuery().use { r ->
                r.next()
                if (r.getInt(1) > count || r.getLong(2) > bytes) throw ContentTooLargeResponse("Trash quota exceeded")
            }
        }
        check(change(db, "DELETE FROM documents WHERE account_id=? AND id=?", user, id) == 1)
    }

    fun list(db: Connection, user: String) = db.prepareStatement(
        "SELECT id,expires_at,metadata IS NOT NULL FROM trash WHERE account_id=? AND expires_at > $NOW ORDER BY expires_at DESC,id"
    ).use { q ->
        q.setString(1, user)
        q.executeQuery().use { r -> buildList {
            while (r.next()) add(mapOf("id" to r.getString(1), "expiresAt" to r.getLong(2), "hasMetadata" to r.getBoolean(3)))
        } }
    }

    fun metadata(db: Connection, user: String, id: String) = db.prepareStatement(
        "SELECT metadata FROM trash WHERE account_id=? AND id=? AND expires_at > $NOW"
    ).use { q ->
        q.setString(1, user); q.setString(2, id)
        q.executeQuery().use { r ->
            if (!r.next()) throw NotFoundResponse("Document not found")
            r.getBytes(1) ?: throw NotFoundResponse("Metadata not found")
        }
    }

    fun restore(db: Connection, user: String, id: String) {
        try {
            val restored = change(db, """INSERT INTO documents(id,account_id,ciphertext,created_at)
                SELECT id,account_id,ciphertext,created_at FROM trash
                WHERE account_id=? AND id=? AND expires_at > $NOW""", user, id)
            if (restored != 1) throw NotFoundResponse("Document not found")
        } catch (e: java.sql.SQLException) {
            if (e.errorCode == 19) throw ConflictResponse("Document ID in use")
            throw e
        }
        change(db, """INSERT INTO document_metadata(document_id,ciphertext)
            SELECT id,metadata FROM trash WHERE account_id=? AND id=? AND metadata IS NOT NULL""", user, id)
        check(change(db, "DELETE FROM trash WHERE account_id=? AND id=?", user, id) == 1)
    }
}
