package io.github.happyx94.okcassette.junit4

import io.github.happyx94.okcassette.Mode
import io.github.happyx94.okcassette.OkCassette
import io.github.happyx94.okcassette.Tape
import io.github.happyx94.okcassette.TapeStorage
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class RuleTest {
    private val cassette = OkCassette.Builder().storage(TapeStorage.classpath()).build()
    private val client = OkHttpClient.Builder().addInterceptor(cassette).build()

    @get:Rule
    val tapes = OkCassetteRule(cassette)

    private fun ping(): String =
        client.newCall(Request.Builder().url("https://api.example.com/ping").build()).execute().use { it.body.string() }

    @Test
    @Tape("shared")
    fun namedTape() {
        assertEquals("shared", ping())
        assertEquals(Mode.REPLAY, cassette.mode)
    }

    @Test
    @Tape
    fun usesDefaultName() {
        assertEquals("RuleTest/usesDefaultName", cassette.tapeName)
        assertEquals("default-name", ping())
    }

    @Test
    fun noAnnotationNoTape() {
        assertNull(cassette.tapeName)
    }
}
