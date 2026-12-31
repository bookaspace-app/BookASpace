package app.bookaspace.telegram

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TelegramBotClientTests {
    @Test
    fun `When Telegram does not answer the token is in nothing that could be logged`() = runBlocking {
        val token = "123456:test-token"
        // Takes calls, and never answers them
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { silent ->
            HttpClient(CIO) { install(HttpTimeout) { requestTimeoutMillis = 200 } }.use { http ->
                val bot = TelegramBotClient(token, http, "http://127.0.0.1:${silent.localPort}")

                val failure = assertFailsWith<TelegramUnreachableException> { bot.getMe() }

                // The message, and those of all that caused it
                assertFalse(failure.stackTraceToString().contains(token), "The token is in what is thrown")
                assertTrue(failure.message!!.contains("getMe"))
                assertTrue(failure.message!!.contains("Timeout"), failure.message)
            }
        }
    }
}
