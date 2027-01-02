package ru.documentvault.desktop

import org.junit.jupiter.api.io.TempDir
import ru.documentvault.core.VaultCrypto
import ru.documentvault.server.VaultServer
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.*

class TrashTest {
    @TempDir lateinit var temp: Path
    @Test fun `restore original encrypted data without cross-account access or lost updates`() {
        val db = temp.resolve("vault.db")
        val server = VaultServer(db, maxDocuments = 1)
        val app = server.app().start("127.0.0.1", 0)
        try {
            val api = VaultApi("http://127.0.0.1:${app.port()}")
            fun login(name: String): String {
                api.register(name, "test password 123", "test recovery 123".toCharArray())
                return api.login(name, "test password 123")
            }
            val alice = login("alice")
            val bob = login("bob")
            val id = UUID.randomUUID().toString()
            val key = api.unlock(alice, "test recovery 123".toCharArray())
            val file = VaultCrypto.encrypt(key, byteArrayOf(1,2), "document:$id".toByteArray())
            fun metadata(name: String) = VaultCrypto.encrypt(key, """{"name":"$name","folder":"work","text":"private"}""".toByteArray(), "metadata:$id".toByteArray())
            api.upload(alice, id, file)
            val a = metadata("first")
            val b = metadata("second")
            api.updateMetadata(alice, id, a, null)
            api.updateMetadata(alice, id, b, a)
            assertEquals(412, assertFailsWith<ApiException> { api.updateMetadata(alice, id, metadata("lost"), a) }.status)
            api.moveToTrash(alice, id)
            assertTrue(api.list(alice).isEmpty())
            assertEquals(404, assertFailsWith<ApiException> { api.download(alice, id) }.status)
            assertTrue(api.trash(bob, key).isEmpty())
            assertEquals(404, assertFailsWith<ApiException> { api.restore(bob, id) }.status)
            assertTrue(api.trash(alice, key).single().toString().startsWith("second"))
            val another = UUID.randomUUID().toString()
            api.upload(alice, another, file)
            assertEquals(413, assertFailsWith<ApiException> { api.restore(alice, id) }.status)
            assertEquals(id, api.trash(alice, key).single().id)
            fun expire() = DriverManager.getConnection("jdbc:sqlite:$db").use { c ->
                c.createStatement().use { it.executeUpdate("UPDATE trash SET expires_at=0") }
            }
            expire()
            assertEquals(404, assertFailsWith<ApiException> { api.restore(alice, id) }.status)
            assertEquals(1, server.expireTrash())
            api.moveToTrash(alice, another)
            api.restore(alice, another)
            api.moveToTrash(alice, id = another)
            expire()
            api.upload(alice, id, file)
            api.saveMetadata(alice, id, b)
            api.moveToTrash(alice, id)
            api.restore(alice, id)
            assertContentEquals(file, api.download(alice, id))
            assertContentEquals(b, api.metadata(alice, id))
            assertTrue(api.trash(alice, key).isEmpty())
            key.fill(0)
        } finally { app.stop() }
    }
}
