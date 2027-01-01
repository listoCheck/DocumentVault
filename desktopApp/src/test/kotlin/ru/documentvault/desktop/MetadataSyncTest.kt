package ru.documentvault.desktop

import org.junit.jupiter.api.io.TempDir
import ru.documentvault.core.VaultCrypto
import ru.documentvault.server.VaultServer
import ru.documentvault.sync.MetadataSync
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

class MetadataSyncTest {
    @TempDir lateinit var temp: Path

    @Test fun `encrypted sync handles cold cache edits deletion corruption and isolation`() {
        val server = VaultServer(temp.resolve("test.db")).app()
        server.start("127.0.0.1", 0)
        val key = VaultCrypto.newMasterKey()
        try {
            val api = VaultApi("http://127.0.0.1:${server.port()}")
            fun login(name: String): String {
                api.register(name, "test password 123", "test recovery 123".toCharArray())
                return api.login(name, "test password 123")
            }
            val token = login("first")
            val other = login("second")
            val dir = temp.resolve("cache")
            val ids = List(3) { UUID.randomUUID().toString() }
            for (id in ids) api.upload(token, id, VaultCrypto.encrypt(key, byteArrayOf(1), "document:$id".toByteArray()))
            fun put(id: String, name: String) = api.saveMetadata(token, id,
                VaultCrypto.encrypt(key, name.toByteArray(), "metadata:$id".toByteArray()))
            put(ids[0], "private-title")
            put(ids[1], "second-title")
            val results = linkedMapOf<String,String?>()
            val read = MetadataSync.Row { id, data ->
                results[id] = data?.let { VaultCrypto.decrypt(key, it, "metadata:$id".toByteArray()).decodeToString() }
            }
            val remote = api.inventory(token)
            val before = api.revisions(token)
            assertEquals("", before[ids[2]])
            assertEquals(MetadataSync.revision(api.metadata(token, ids[0])), before[ids[0]])
            val cold = remote.delta(byteArrayOf())!!
            assertFalse(cold.decodeToString().contains("private-title"))
            MetadataSync(dir, "first").sync(remote, read)
            assertEquals(api.list(token), results.keys.toList())
            assertEquals("private-title", results[ids[0]])
            assertNull(results[ids[2]])
            val file = Files.list(dir).use { it.findFirst().get() }
            assertFalse(Files.readAllBytes(file).decodeToString().contains("private-title"))
            assertFalse(MetadataSync(dir, "second").preview(read))
            assertEquals(2, api.inventory(other).delta(byteArrayOf())!!.size)
            val cache = MetadataSync(dir, "first")
            results.clear()
            assertTrue(cache.preview(read))
            assertEquals(2, results.size)
            val sizes = mutableListOf<Int>()
            val recording = object : MetadataSync.Remote by remote {
                override fun delta(known: ByteArray) = remote.delta(known)!!.also { sizes.add(it.size) }
            }
            cache.sync(recording, read)
            assertEquals(cold.size - ids.take(2).sumOf { api.metadata(token, it)!!.size }, sizes.single())
            put(ids[0], "changed")
            assertNotEquals(before[ids[0]], api.revisions(token)[ids[0]])
            api.delete(token, ids[1])
            results.clear()
            cache.sync(recording, read)
            assertEquals("changed", results[ids[0]])
            assertFalse(ids[1] in results)
            Files.write(file, byteArrayOf(1,2,3))
            val damaged = MetadataSync(dir, "first")
            assertFalse(damaged.preview(read))
            damaged.sync(remote, read)
            assertEquals("changed", results[ids[0]])
            // Exceed the batch budget and check the ordered, bounded fallback.
            val big = "x".repeat(900_000)
            repeat(5) {
                val id = UUID.randomUUID().toString()
                api.upload(token, id, VaultCrypto.encrypt(key, byteArrayOf(1), "document:$id".toByteArray()))
                put(id, big)
            }
            results.clear()
            damaged.sync(remote, read)
            assertEquals(api.list(token), results.keys.toList())
            assertEquals(5, results.values.count { it == big })
            api.logout(token)
            assertEquals(401, assertFailsWith<ApiException> { damaged.sync(remote, read) }.status)
        } finally { key.fill(0); server.stop() }
    }
}
