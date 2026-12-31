package io.github.happyx94.okcassette

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class OkCassetteTest {
    @TempDir
    lateinit var dir: File

    private val server = MockWebServer()

    @BeforeEach
    fun setUp() {
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun cassette(configure: OkCassette.Builder.() -> Unit = {}): OkCassette =
        OkCassette.Builder().tapeRoot(dir).apply(configure).build()

    private fun client(cassette: OkCassette) = OkHttpClient.Builder().addInterceptor(cassette).build()

    private fun OkHttpClient.get(path: String, vararg headers: Pair<String, String>): Response {
        val builder = Request.Builder().url(server.url(path))
        headers.forEach { builder.header(it.first, it.second) }
        return newCall(builder.build()).execute()
    }

    private fun OkHttpClient.post(path: String, body: String): Response =
        newCall(
            Request.Builder().url(server.url(path)).post(body.toRequestBody("application/json".toMediaType())).build(),
        ).execute()

    private fun ok(body: String, contentType: String = "application/json") =
        MockResponse.Builder().code(200).addHeader("Content-Type", contentType).body(body).build()

    private fun tapeText(name: String) = File(dir, "$name.json").readText()

    @Test
    fun recordThenReplayWithoutNetwork() {
        server.enqueue(ok("""{"id":1,"name":"ada"}"""))
        server.enqueue(MockResponse.Builder().code(201).addHeader("Location", "/users/2").body("created").build())
        val cassette = cassette()
        val client = client(cassette)

        cassette.withTape("users", Mode.RECORD) {
            client.get("/users/1").use { assertEquals("""{"id":1,"name":"ada"}""", it.body.string()) }
            client.post("/users", """{"name":"bob"}""").use { assertEquals(201, it.code) }
        }
        assertEquals(2, server.requestCount)
        val text = tapeText("users")
        assertTrue(text.contains("\"okcassette\": 1"), text)
        assertTrue(text.contains("\"body\": \"{\\\"id\\\":1,\\\"name\\\":\\\"ada\\\"}\""), text)
        assertTrue(text.contains("\"Location: /users/2\""), text)

        server.close()
        cassette.withTape("users", Mode.REPLAY) {
            client.get("/users/1").use {
                assertEquals(200, it.code)
                assertEquals("application/json", it.header("Content-Type"))
                assertEquals("""{"id":1,"name":"ada"}""", it.body.string())
                assertEquals("application/json", it.body.contentType().toString())
            }
            client.post("/users", """{"name":"bob"}""").use {
                assertEquals(201, it.code)
                assertEquals("/users/2", it.header("Location"))
                assertEquals("created", it.body.string())
            }
        }
    }

    @Test
    fun defaultModeIsReplay() {
        val cassette = cassette()
        cassette.insert("missing")
        assertEquals(Mode.REPLAY, cassette.mode)
        cassette.eject()
        assertNull(cassette.tapeName)
    }

    @Test
    fun replayOfMissingTapeExplainsHowToRecord() {
        val cassette = cassette()
        val client = client(cassette)
        cassette.insert("nope", Mode.REPLAY)
        val e = assertThrows<NoMatchException> { client.get("/x") }
        assertTrue(e.message!!.contains("doesn't exist"), e.message)
        assertTrue(e.message!!.contains("nope.json"), e.message)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun noMatchListsCandidatesAndWhatDiffered() {
        server.enqueue(ok("a"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/a").close() }

        cassette.insert("t", Mode.REPLAY)
        val e = assertThrows<NoMatchException> { client.post("/a", "{}") }
        val msg = e.message!!
        assertTrue(msg.contains("POST " + server.url("/a")), msg)
        assertTrue(msg.contains("#1 GET " + server.url("/a")), msg)
        assertTrue(msg.contains("differs: method"), msg)
        assertTrue(msg.contains("RECORD_NEW"), msg)
    }

    @Test
    fun noMatchReachesAsyncCallbacksAsFailure() {
        val cassette = cassette()
        val client = client(cassette)
        cassette.insert("empty", Mode.REPLAY)
        val error = AtomicReference<IOException>()
        val latch = CountDownLatch(1)
        client.newCall(Request.Builder().url("https://api.example.com/x").build()).enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    error.set(e)
                    latch.countDown()
                }

                override fun onResponse(call: Call, response: Response) {
                    response.close()
                    latch.countDown()
                }
            },
        )
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertTrue(error.get() is NoMatchException, error.get().toString())
    }

    @Test
    fun defaultMatchersIgnoreHeadersAndBody() {
        server.enqueue(ok("one"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.post("/p", """{"a":1}""").close() }
        cassette.withTape("t", Mode.REPLAY) {
            client.post("/p", """{"a":2}""").use { assertEquals("one", it.body.string()) }
        }
    }

    @Test
    fun bodyMatcherSeparatesRequestsBySameUrl() {
        server.enqueue(ok("for-1"))
        server.enqueue(ok("for-2"))
        val cassette = cassette { matchers(Matchers.method, Matchers.url, Matchers.body) }
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) {
            client.post("/q", """{"n":1}""").close()
            client.post("/q", """{"n":2}""").close()
        }
        cassette.withTape("t", Mode.REPLAY) {
            client.post("/q", """{"n":2}""").use { assertEquals("for-2", it.body.string()) }
            client.post("/q", """{"n":1}""").use { assertEquals("for-1", it.body.string()) }
            val e = assertThrows<NoMatchException> { client.post("/q", """{"n":3}""") }
            assertTrue(e.message!!.contains("differs: body"), e.message)
        }
    }

    @Test
    fun queryMatcherIgnoresParameterOrder() {
        server.enqueue(ok("found"))
        val cassette = cassette { matchers(Matchers.method, Matchers.host, Matchers.path, Matchers.query) }
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/search?a=1&b=2").close() }
        cassette.withTape("t", Mode.REPLAY) {
            client.get("/search?b=2&a=1").use { assertEquals("found", it.body.string()) }
            assertThrows<NoMatchException> { client.get("/search?a=1&b=3") }
        }
    }

    @Test
    fun headerMatcher() {
        server.enqueue(ok("en"))
        server.enqueue(ok("fr"))
        val cassette = cassette { matchers(Matchers.method, Matchers.url, Matchers.header("Accept-Language")) }
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) {
            client.get("/hello", "Accept-Language" to "en").close()
            client.get("/hello", "Accept-Language" to "fr").close()
        }
        cassette.withTape("t", Mode.REPLAY) {
            client.get("/hello", "Accept-Language" to "fr").use { assertEquals("fr", it.body.string()) }
            client.get("/hello", "Accept-Language" to "en").use { assertEquals("en", it.body.string()) }
        }
    }

    @Test
    fun customMatcherNameShowsInErrors() {
        val cassette = cassette {
            matchers(Matchers.method, Matchers.named("same-tenant") { r, a -> r.headers["X-Tenant"] == a.headers["X-Tenant"] })
        }
        server.enqueue(ok("t1"))
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/x", "X-Tenant" to "1").close() }
        cassette.insert("t", Mode.REPLAY)
        val e = assertThrows<NoMatchException> { client.get("/x", "X-Tenant" to "2") }
        assertTrue(e.message!!.contains("differs: same-tenant"), e.message)
    }

    @Test
    fun secretsAreRedactedOnTapeButStillSentAndMatched() {
        server.enqueue(
            MockResponse.Builder().code(200)
                .addHeader("Set-Cookie", "session=s3cr3t-cookie; HttpOnly")
                .addHeader("Content-Type", "text/plain")
                .body("hi")
                .build(),
        )
        val cassette = cassette {
            redactHeaders("X-Custom-Token")
            redactQueryParameters("api_key")
        }
        val client = client(cassette)
        cassette.withTape("secrets", Mode.RECORD) {
            client.get(
                "/me?api_key=k3y-value&page=2",
                "Authorization" to "Bearer t0ken-value",
                "Cookie" to "CF_Authorization=jwt-value",
                "cf-access-client-secret" to "cf-s3cret",
                "X-Custom-Token" to "custom-value",
                "Accept" to "text/plain",
            ).use { assertEquals("hi", it.body.string()) }
        }
        val sent = server.takeRequest()
        assertEquals("Bearer t0ken-value", sent.headers["Authorization"])
        assertEquals("k3y-value", sent.url.queryParameter("api_key"))

        val text = tapeText("secrets")
        for (secret in listOf("t0ken-value", "jwt-value", "cf-s3cret", "custom-value", "k3y-value", "s3cr3t-cookie")) {
            assertFalse(text.contains(secret), "$secret leaked:\n$text")
        }
        assertTrue(text.contains("\"Authorization: REDACTED\""), text)
        assertTrue(text.contains("\"Set-Cookie: REDACTED\""), text)
        assertTrue(text.contains("api_key=REDACTED&page=2"), text)
        assertTrue(text.contains("\"Accept: text/plain\""), text)

        cassette.withTape("secrets", Mode.REPLAY) {
            client.get("/me?api_key=another-key&page=2", "Authorization" to "Bearer other").use {
                assertEquals("hi", it.body.string())
            }
        }
    }

    @Test
    fun keepHeadersRemovesADefaultRedaction() {
        server.enqueue(ok("x"))
        val cassette = cassette { keepHeaders("Authorization") }
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/x", "Authorization" to "Basic public").close() }
        assertTrue(tapeText("t").contains("\"Authorization: Basic public\""))
    }

    @Test
    fun filtersScrubBodies() {
        server.enqueue(ok("""{"access_token":"abc123","expires_in":60}"""))
        val cassette = cassette {
            filterResponses { r ->
                r.copy(body = Buffer().writeUtf8(r.body.utf8().replace(Regex("\"access_token\":\"[^\"]*\""), "\"access_token\":\"x\"")).readByteString())
            }
        }
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) {
            client.post("/token", "{}").use {
                assertEquals("41", it.header("Content-Length"))
                assertTrue(it.body.string().contains("abc123"))
            }
        }
        val text = tapeText("t")
        assertFalse(text.contains("abc123"), text)
        cassette.withTape("t", Mode.REPLAY) {
            client.post("/token", "{}").use {
                val body = it.body.string()
                assertEquals("""{"access_token":"x","expires_in":60}""", body)
                assertEquals(body.length.toString(), it.header("Content-Length"))
            }
        }
    }

    @Test
    fun contentLengthSetByAFilterIsKept() {
        server.enqueue(ok("secret-token"))
        val cassette = cassette {
            filterResponses { r ->
                r.copy(
                    headers = r.headers.newBuilder().set("Content-Length", "1").build(),
                    body = Buffer().writeUtf8("x").readByteString(),
                )
            }
        }
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/a").close() }
        cassette.withTape("t", Mode.REPLAY) { client.get("/a").use { assertEquals("1", it.header("Content-Length")) } }
        assertTrue(tapeText("t").contains("\"Content-Length: 1\""), tapeText("t"))
    }

    @Test
    fun binaryBodiesRoundTripAsBase64() {
        val png = ByteArray(300) { (it * 7 + 0x89).toByte() }
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(png)).build(),
        )
        val upload = byteArrayOf(0, 1, 2, -1, -2, 10, 13)
        val cassette = cassette { matchers(Matchers.method, Matchers.url, Matchers.body) }
        val client = client(cassette)
        val request = {
            Request.Builder().url(server.url("/img"))
                .put(upload.toRequestBody("application/octet-stream".toMediaType()))
                .build()
        }
        cassette.withTape("bin", Mode.RECORD) {
            client.newCall(request()).execute().use { assertArrayEquals(png, it.body.bytes()) }
        }
        assertArrayEquals(upload, server.takeRequest().body!!.toByteArray())
        val text = tapeText("bin")
        assertTrue(text.contains("\"bodyBase64\": \"${upload.toByteString().base64()}\""), text)
        assertTrue(text.contains("\"bodyBase64\": \"${png.toByteString().base64()}\""), text)

        server.close()
        cassette.withTape("bin", Mode.REPLAY) {
            client.newCall(request()).execute().use {
                assertEquals("image/png", it.body.contentType().toString())
                assertArrayEquals(png, it.body.bytes())
            }
        }
    }

    @Test
    fun textBodyThatIsNotUtf8IsStoredAsBase64() {
        val latin1 = "caf\u00e9".toByteArray(Charsets.ISO_8859_1)
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "text/plain; charset=iso-8859-1")
                .body(Buffer().write(latin1)).build(),
        )
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/l").close() }
        assertTrue(tapeText("t").contains("bodyBase64"))
        server.close()
        cassette.withTape("t", Mode.REPLAY) { client.get("/l").use { assertArrayEquals(latin1, it.body.bytes()) } }
    }

    private fun recordCounter(name: String, cassette: OkCassette, client: OkHttpClient) {
        for (i in 1..3) server.enqueue(ok("$i"))
        cassette.withTape(name, Mode.RECORD) {
            repeat(3) { client.get("/count").close() }
        }
    }

    @Test
    fun sequentialReplayReturnsResponsesInOrderThenRepeatsLast() {
        val cassette = cassette()
        val client = client(cassette)
        recordCounter("seq", cassette, client)
        server.close()
        cassette.withTape("seq") {
            val bodies = (1..5).map { client.get("/count").use { it.body.string() } }
            assertEquals(listOf("1", "2", "3", "3", "3"), bodies)
        }
    }

    @Test
    fun strictSequentialFailsWhenExhausted() {
        val cassette = cassette { replayOrder(ReplayOrder.SEQUENTIAL_STRICT) }
        val client = client(cassette)
        recordCounter("seq", cassette, client)
        cassette.withTape("seq", Mode.REPLAY) {
            repeat(3) { client.get("/count").close() }
            val e = assertThrows<NoMatchException> { client.get("/count") }
            assertTrue(e.message!!.contains("already used"), e.message)
        }
    }

    @Test
    fun firstMatchAlwaysReturnsFirst() {
        val cassette = cassette { replayOrder(ReplayOrder.FIRST_MATCH) }
        val client = client(cassette)
        recordCounter("seq", cassette, client)
        cassette.withTape("seq", Mode.REPLAY) {
            assertEquals(listOf("1", "1"), (1..2).map { client.get("/count").use { it.body.string() } })
        }
    }

    @Test
    fun recordNewReplaysKnownAndAppendsNew() {
        server.enqueue(ok("old"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/old").close() }
        server.enqueue(ok("new"))
        cassette.withTape("t", Mode.RECORD_NEW) {
            client.get("/old").use { assertEquals("old", it.body.string()) }
            client.get("/new").use { assertEquals("new", it.body.string()) }
        }
        assertEquals(2, server.requestCount)
        server.close()
        cassette.withTape("t", Mode.REPLAY) {
            client.get("/old").use { assertEquals("old", it.body.string()) }
            client.get("/new").use { assertEquals("new", it.body.string()) }
        }
    }

    @Test
    fun recordNewRecordsRepeatsBeyondTheTape() {
        server.enqueue(ok("1"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/n").close() }
        server.enqueue(ok("2"))
        cassette.withTape("t", Mode.RECORD_NEW) {
            assertEquals(listOf("1", "2"), (1..2).map { client.get("/n").use { it.body.string() } })
        }
        assertTrue(tapeText("t").split("\"method\"").size == 3)
    }

    @Test
    fun recordOverwritesExistingTape() {
        server.enqueue(ok("first"))
        server.enqueue(ok("second"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/a").close() }
        cassette.withTape("t", Mode.RECORD) { client.get("/b").close() }
        val text = tapeText("t")
        assertFalse(text.contains("/a\""), text)
        assertTrue(text.contains("/b\""), text)
    }

    @Test
    fun recordWithoutRequestsLeavesTapeAlone() {
        server.enqueue(ok("keep"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/a").close() }
        val before = tapeText("t")
        cassette.withTape("t", Mode.RECORD) { }
        assertEquals(before, tapeText("t"))
    }

    @Test
    fun recordReplacesATapeThatNoLongerParses() {
        File(dir, "t.json").writeText("<<<<<<< HEAD\n{\"okcassette\": 1, \"interactions\": []}\n=======\n")
        assertThrows<IllegalArgumentException> { cassette().insert("t", Mode.REPLAY) }
        server.enqueue(ok("fresh"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("t", Mode.RECORD) { client.get("/a").close() }
        cassette.withTape("t", Mode.REPLAY) { client.get("/a").use { assertEquals("fresh", it.body.string()) } }
    }

    @Test
    fun recordNewStillRejectsATapeThatNoLongerParses() {
        File(dir, "t.json").writeText("{\"okcassette\": 1, \"interactions\": [")
        val e = assertThrows<IllegalArgumentException> { cassette().insert("t", Mode.RECORD_NEW) }
        assertTrue(e.message!!.contains("Can't read tape 't'"), e.message)
    }

    @Test
    fun passthroughDoesNotTouchTapes() {
        server.enqueue(ok("live"))
        val cassette = cassette()
        val client = client(cassette)
        cassette.withTape("pt", Mode.PASSTHROUGH) { client.get("/x").use { assertEquals("live", it.body.string()) } }
        assertFalse(File(dir, "pt.json").exists())
    }

    @Test
    fun systemPropertyOverridesDefaultMode() {
        System.setProperty(OkCassette.MODE_PROPERTY, "record-new")
        try {
            val cassette = cassette()
            cassette.insert("t")
            assertEquals(Mode.RECORD_NEW, cassette.mode)
            cassette.eject()
            cassette.insert("t", Mode.REPLAY)
            assertEquals(Mode.REPLAY, cassette.mode)
            cassette.eject()
        } finally {
            System.clearProperty(OkCassette.MODE_PROPERTY)
        }
    }

    @Test
    fun requiresTape() {
        val client = client(cassette())
        val e = assertThrows<OkCassetteException> { client.get("/x") }
        assertTrue(e.message!!.contains("No tape inserted"))
    }

    @Test
    fun rejectsSecondInsertAndBadNames() {
        val cassette = cassette()
        cassette.insert("a")
        assertThrows<IllegalStateException> { cassette.insert("b") }
        cassette.eject()
        for (bad in listOf("", "../x", "a//b", "a/./b", "with space", "/abs")) {
            assertThrows<IllegalArgumentException>({ "accepted '$bad'" }) { cassette.insert(bad) }
        }
        cassette.insert("nested/dir/name-1_2.v3")
        cassette.eject()
    }

    @Test
    fun rejectsNetworkInterceptorUse() {
        server.enqueue(ok("x"))
        val cassette = cassette()
        val client = OkHttpClient.Builder().addNetworkInterceptor(cassette).build()
        cassette.insert("t", Mode.RECORD)
        val e = assertThrows<OkCassetteException> { client.get("/x") }
        assertTrue(e.message!!.contains("addInterceptor"))
    }

    @Test
    fun corruptTapeFailsOnInsertWithLocation() {
        File(dir, "bad.json").writeText("{\"okcassette\": 1, \"interactions\": [ {\"request\": 3} ]}")
        val e = assertThrows<IllegalArgumentException> { cassette().insert("bad") }
        assertTrue(e.message!!.contains("bad.json"), e.message)
        assertTrue(e.message!!.contains("interactions[0].request"), e.message)
    }

    @Test
    fun replaysCommittedTapeFromClasspath() {
        val cassette = OkCassette.Builder().storage(TapeStorage.classpath()).build()
        val client = OkHttpClient.Builder().addInterceptor(cassette).build()
        cassette.withTape("example/users") {
            val response = client.newCall(Request.Builder().url("https://api.example.com/users/42").build()).execute()
            response.use {
                assertEquals(200, it.code)
                assertEquals("""{"id":42,"name":"Grace"}""", it.body.string())
            }
        }
        cassette.insert("example/users", Mode.RECORD_NEW)
        val e = assertThrows<OkCassetteException> {
            // Not on the tape, goes to the "network", then recording fails because the classpath is read-only.
            OkHttpClient.Builder().addInterceptor(cassette).addInterceptor(fakeNetwork("{}")).build()
                .newCall(Request.Builder().url("https://api.example.com/other").build()).execute()
        }
        assertTrue(e.message!!.contains("read-only"), e.message)
        cassette.eject()
    }

    @Test
    fun concurrentRecordingKeepsEveryInteraction() {
        val cassette = cassette()
        val client = OkHttpClient.Builder().addInterceptor(cassette).addInterceptor(fakeNetwork("ok")).build()
        val pool = Executors.newFixedThreadPool(8)
        cassette.withTape("many", Mode.RECORD) {
            val futures = (1..40).map { i ->
                pool.submit {
                    client.newCall(Request.Builder().url("https://api.example.com/item/$i").build()).execute().close()
                }
            }
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
        }
        pool.shutdown()
        cassette.withTape("many", Mode.REPLAY) {
            for (i in 1..40) {
                client.newCall(Request.Builder().url("https://api.example.com/item/$i").build()).execute().use {
                    assertEquals("ok", it.body.string())
                }
            }
        }
    }

    /** Answers every request locally so tests can use example.com URLs. Must be added after the cassette. */
    private fun fakeNetwork(body: String) = Interceptor { chain ->
        Response.Builder()
            .request(chain.request())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "text/plain")
            .body(body.toResponseBody())
            .build()
    }
}
