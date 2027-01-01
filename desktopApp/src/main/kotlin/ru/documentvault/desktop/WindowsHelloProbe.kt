package ru.documentvault.desktop

import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom

/** Explicit, interactive hardware check with a random test key, never a user's vault. */
object WindowsHelloProbe {
    @JvmStatic fun main(args: Array<String>) {
        require(args.contentEquals(arrayOf("--interactive"))) { "Run with --interactive to test Windows Hello with synthetic data." }
        val directory = Files.createTempDirectory("documentvault-hello-test-")
        val provider = PassportHelloProvider()
        val store = WindowsHelloStore(directory, provider)
        val master = ByteArray(32).also(SecureRandom()::nextBytes)
        val identity = "hello-self-test"
        try {
            println("HELLO: confirm enrolment in the Windows dialog.")
            store.enable(identity, master)
            println("HELLO: enrolment passed; silent decryption was rejected. Confirm a second Windows dialog.")
            val opened = store.unlock(identity)
            try { check(MessageDigest.isEqual(master, opened)) } finally { opened.fill(0) }
            println("HELLO: repeated unlock passed. Press ENTER in this terminal to start the separate CANCELLATION check.")
            readln()
            val cancellation = WindowsHelloStore(directory, PassportHelloProvider("DocumentVault — ПРОВЕРКА ОТМЕНЫ: нажмите Отмена"))
            var cancelled = false
            try { cancellation.unlock(identity).fill(0) }
            catch (e: IllegalStateException) {
                check(e.message?.contains("отменено") == true) { "Unexpected cancellation result: ${e.message}" }
                cancelled = true
            }
            check(cancelled) { "Cancellation was not tested: the last dialog must be cancelled." }
            println("HELLO: PASS - enrolment, mandatory gesture, repeated unlock, cancellation.")
        } finally {
            master.fill(0)
            store.disable(identity)
            Files.deleteIfExists(directory)
        }
    }
}
