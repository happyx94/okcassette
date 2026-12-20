package io.github.happyx94.okcassette.junit5

import io.github.happyx94.okcassette.Mode
import io.github.happyx94.okcassette.OkCassette
import io.github.happyx94.okcassette.Tape
import io.github.happyx94.okcassette.TapeStorage
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.RepetitionInfo
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class ExtensionTest {
    private val cassette = OkCassette.Builder().storage(TapeStorage.classpath()).build()
    private val client = OkHttpClient.Builder().addInterceptor(cassette).build()

    @JvmField
    @RegisterExtension
    val tapes = OkCassetteExtension(cassette)

    private fun ping(): String =
        client.newCall(Request.Builder().url("https://api.example.com/ping").build()).execute().use { it.body.string() }

    @Test
    @Tape("shared")
    fun methodAnnotationPicksTape() {
        assertEquals("shared", cassette.tapeName)
        assertEquals(Mode.REPLAY, cassette.mode)
        assertEquals("shared", ping())
    }

    @Test
    @Tape("shared", mode = Mode.PASSTHROUGH)
    fun annotationModeWins() {
        assertEquals(Mode.PASSTHROUGH, cassette.mode)
    }

    @Test
    fun noAnnotationNoTape() {
        assertNull(cassette.tapeName)
    }

    @Nested
    @Tape
    inner class ClassLevel {
        @Test
        fun usesPerMethodTape() {
            assertEquals("ExtensionTest/ClassLevel/usesPerMethodTape", cassette.tapeName)
            assertEquals("per-method", ping())
        }

        @RepeatedTest(2)
        fun repeated(info: RepetitionInfo) {
            assertEquals("ExtensionTest/ClassLevel/repeated-${info.currentRepetition}", cassette.tapeName)
            assertEquals("rep-${info.currentRepetition}", ping())
        }

        @Test
        @Tape("shared")
        fun methodOverridesClass() {
            assertEquals("shared", ping())
        }
    }
}
