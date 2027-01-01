package ru.documentvault.desktop

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.UUID
import javax.crypto.Cipher
import kotlin.test.*

class WindowsHelloStoreTest {
    @TempDir lateinit var temp: Path
    private class Provider : HelloKeyProvider {
        val keys = mutableMapOf<String, KeyPair>()
        var cancel = false
        var allowSilent = false
        var invalidPolicy = false
        var lastPlain: ByteArray? = null
        override fun create(): String = UUID.randomUUID().toString().also {
            keys[it] = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        }
        override fun encrypt(alias: String, plaintext: ByteArray): ByteArray {
            lastPlain = plaintext
            return Cipher.getInstance("RSA/ECB/PKCS1Padding").run { init(Cipher.ENCRYPT_MODE, keys.getValue(alias).public); doFinal(plaintext) }
        }
        override fun decrypt(alias: String, ciphertext: ByteArray, silent: Boolean): ByteArray {
            if (cancel) error("cancelled")
            if (invalidPolicy) error("invalid policy")
            if (silent && !allowSilent) throw HelloGestureRequired()
            return Cipher.getInstance("RSA/ECB/PKCS1Padding").run { init(Cipher.DECRYPT_MODE, keys.getValue(alias).private); doFinal(ciphertext) }
        }
        override fun delete(alias: String) { keys.remove(alias) }
    }
    @Test fun `round trip survives restart and binds account and server`() {
        val provider = Provider(); val store = WindowsHelloStore(temp, provider)
        val account = "https://vault.example\u0000alice"; val master = ByteArray(32) { 41 }
        store.enable(account, master)
        assertTrue(store.configured(account))
        assertArrayEquals(master, WindowsHelloStore(temp, provider).unlock(account))
        assertTrue(provider.lastPlain!!.all { it == 0.toByte() })
        val record = Files.list(temp).use { it.findFirst().get() }
        assertFalse(Files.readString(record).contains(java.util.Base64.getEncoder().encodeToString(master)))
        val otherAccount = "https://other.example\u0000alice"
        store.enable(otherAccount, ByteArray(32) { 12 })
        val otherRecord = Files.list(temp).use { paths -> paths.filter { it != record }.findFirst().get() }
        Files.copy(record, otherRecord, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        assertFails { store.unlock(otherAccount) }
    }
    @Test fun `cancelled or failed re-enrolment preserves old working key`() {
        val provider = Provider(); val store = WindowsHelloStore(temp, provider); val master = ByteArray(32) { 3 }
        store.enable("alice", master); val original = provider.keys.keys.single()
        provider.cancel = true
        assertFails { store.enable("alice", ByteArray(32) { 4 }) }
        assertEquals(setOf(original), provider.keys.keys)
        assertFails { store.unlock("alice") }
        provider.cancel = false
        assertArrayEquals(master, store.unlock("alice"))
    }
    @Test fun `rejects silent provider and never saves an unprotected key`() {
        val provider = Provider().apply { allowSilent = true }
        val store = WindowsHelloStore(temp, provider)
        assertFails { store.enable("alice", ByteArray(32)) }
        assertFalse(store.configured("alice")); assertTrue(provider.keys.isEmpty())
    }
    @Test fun `corrupt envelope and deleted device key fail closed`() {
        val provider = Provider(); val store = WindowsHelloStore(temp, provider)
        store.enable("alice", ByteArray(32))
        provider.keys.clear(); assertFails { store.unlock("alice") }
        val file = Files.list(temp).use { it.findFirst().get() }
        val node = ObjectMapper().readTree(Files.readAllBytes(file)) as com.fasterxml.jackson.databind.node.ObjectNode
        node.put("version", 2); Files.write(file, ObjectMapper().writeValueAsBytes(node))
        assertFails { store.unlock("alice") }
    }
    @Test fun `disable removes only selected account and failed policy does not replace record`() {
        val provider = Provider(); val store = WindowsHelloStore(temp, provider)
        store.enable("alice", ByteArray(32)); store.enable("bob", ByteArray(32) { 1 })
        provider.invalidPolicy = true; assertFails { store.enable("alice", ByteArray(32) { 2 }) }
        provider.invalidPolicy = false
        assertArrayEquals(ByteArray(32), store.unlock("alice"))
        store.disable("alice"); assertFalse(store.configured("alice")); assertTrue(store.configured("bob"))
        assertArrayEquals(ByteArray(32) { 1 }, store.unlock("bob")); assertEquals(1, provider.keys.size)
    }
    private fun assertArrayEquals(expected: ByteArray, actual: ByteArray) = assertContentEquals(expected, actual)
}
