package ru.documentvault.desktop

import java.io.IOException
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class VaultConnectionTest {
    @Test fun `login recovers after a single connect timeout`() {
        var attempts = 0
        val result = sendVaultRequest(retryConnect = true) {
            if (++attempts == 1) throw HttpConnectTimeoutException("connect timed out")
            "success"
        }
        assertEquals("success", result)
        assertEquals(2, attempts)
    }

    @Test fun `retry is bounded and disabled for other operations`() {
        for (retry in listOf(true, false)) {
            var attempts = 0
            val timeout = HttpConnectTimeoutException("connect timed out")
            val error = assertFailsWith<IOException> {
                sendVaultRequest(retry) { attempts++; throw timeout }
            }
            assertEquals(if (retry) 2 else 1, attempts)
            assertSame(timeout, error.cause)
            assertTrue(error.message.orEmpty().contains("подключиться"))
        }
    }

    @Test fun `response timeout TLS errors and rejected logins never replay the request`() {
        for (cause in listOf(HttpTimeoutException("response"), SSLHandshakeException("TLS"), ApiException(401), ApiException(429))) {
            var attempts = 0
            val error = assertFailsWith<Exception> {
                sendVaultRequest(retryConnect = true) { attempts++; throw cause }
            }
            assertEquals(1, attempts)
            if (cause is HttpTimeoutException) assertSame(cause, error.cause) else assertSame(cause, error)
        }
    }
}
