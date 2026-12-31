package io.github.happyx94.okcassette

import io.github.happyx94.okcassette.internal.Json
import io.github.happyx94.okcassette.internal.TapeCodec
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Headers.Companion.headersOf
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class TapeCodecTest {
    @Test
    fun jsonRoundTripsTrickyStrings() {
        val s = "quote\" backslash\\ newline\n tab\t ctrl\u0001 del\u007f emoji\uD83D\uDE00 cjk\u4E2D\u6587 sep\u2028"
        val text = Json.write(linkedMapOf("s" to s, "n" to 12L, "b" to true, "z" to null, "l" to listOf<Any>()))
        assertEquals(mapOf("s" to s, "n" to 12L, "b" to true, "z" to null, "l" to emptyList<Any>()), Json.parse(text))
        assertEquals("\uD83D\uDE00", Json.parse("\"\\ud83d\\ude00\""))
    }

    @Test
    fun jsonErrorsHaveLineNumbers() {
        val e = assertThrows<IllegalArgumentException> { Json.parse("{\n  \"a\": tru\n}") }
        assertEquals(true, e.message!!.contains("line 2"), e.message)
    }

    @Test
    fun interactionsRoundTrip() {
        val interaction = Interaction(
            TapeRequest(
                "POST",
                "https://api.example.com/a?x=1&x=2".toHttpUrl(),
                headersOf("Content-Type", "application/json", "X-Dup", "1", "X-Dup", "2"),
                "{\"k\":\"v\"}".encodeUtf8(),
            ),
            TapeResponse(
                404,
                "Not Found",
                Protocol.HTTP_2,
                headersOf("Content-Type", "application/octet-stream"),
                byteArrayOf(1, 2, 3, 0, -1).toByteString(),
            ),
        )
        val get = Interaction(
            TapeRequest("GET", "https://api.example.com/".toHttpUrl(), headersOf(), null),
            TapeResponse(204, "", Protocol.HTTP_1_1, headersOf(), ByteString.EMPTY),
        )
        val decoded = TapeCodec.decode(TapeCodec.encode(listOf(interaction, get)))
        assertEquals(listOf(interaction, get), decoded)
    }

    @Test
    fun ignoresByteOrderMark() {
        val text = "\uFEFF" + TapeCodec.encode(emptyList())
        assertEquals(0, TapeCodec.decode(text).size)
    }

    @Test
    fun rejectsUnknownVersion() {
        val e = assertThrows<IllegalArgumentException> { TapeCodec.decode("{\"okcassette\": 2, \"interactions\": []}") }
        assertEquals(true, e.message!!.contains("version"), e.message)
    }

    @Test
    fun textDetection() {
        assertEquals("{}", TapeCodec.textOrNull("{}".encodeUtf8(), "application/vnd.api+json".toMediaType()))
        assertEquals("a,b", TapeCodec.textOrNull("a,b".encodeUtf8(), "text/csv".toMediaType()))
        assertNull(TapeCodec.textOrNull("abc".encodeUtf8(), "image/png".toMediaType()))
        assertNull(TapeCodec.textOrNull(byteArrayOf(0x41, 0x01).toByteString(), null))
        assertEquals("plain", TapeCodec.textOrNull("plain".encodeUtf8(), null))
        assertNull(TapeCodec.textOrNull(byteArrayOf(-61).toByteString(), "text/plain".toMediaType()))
    }
}
