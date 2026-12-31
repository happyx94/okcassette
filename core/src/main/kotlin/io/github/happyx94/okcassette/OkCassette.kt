package io.github.happyx94.okcassette

import io.github.happyx94.okcassette.internal.TapeCodec
import io.github.happyx94.okcassette.internal.TapeSession
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString
import java.io.File
import java.io.IOException

/**
 * An OkHttp interceptor that records HTTP interactions to tape files and replays them.
 *
 * ```
 * val cassette = OkCassette.Builder().tapeRoot(File("src/test/resources/tapes")).build()
 * val client = OkHttpClient.Builder().addInterceptor(cassette).build()
 *
 * cassette.withTape("github/user", Mode.RECORD_NEW) {
 *     client.newCall(request).execute()
 * }
 * ```
 *
 * Add it with `addInterceptor()`, not `addNetworkInterceptor()`, and preferably last so it sees the request the
 * app actually sends. Request and response bodies are buffered in memory.
 *
 * Calls may run on any thread while a tape is inserted. One tape is inserted at a time, so give each test its own
 * cassette (and client) when tests run in parallel.
 */
public class OkCassette private constructor(builder: Builder) : Interceptor {
    private val storage: TapeStorage = requireNotNull(builder.storage) { "Set tapeRoot() or storage()" }
    private val defaultMode: Mode = builder.mode
    private val matchers: List<RequestMatcher> = builder.matchers.toList()
    private val replayOrder: ReplayOrder = builder.replayOrder
    private val redactedHeaders: Set<String> = builder.redactedHeaders.toSet()
    private val redactedQueryParameters: Set<String> = builder.redactedQueryParameters.toSet()
    private val requestFilters: List<RequestFilter> = builder.requestFilters.toList()
    private val responseFilters: List<ResponseFilter> = builder.responseFilters.toList()

    @Volatile
    private var session: TapeSession? = null

    /** Name of the inserted tape, or null. */
    public val tapeName: String? get() = session?.name

    /** Mode of the inserted tape, or null. */
    public val mode: Mode? get() = session?.mode

    /**
     * Loads tape [name] and starts serving requests from it. [Mode.DEFAULT] picks the `okcassette.mode` system
     * property if set, otherwise the builder's mode. Throws if another tape is still inserted.
     */
    @JvmOverloads
    @Synchronized
    @Throws(IOException::class)
    public fun insert(name: String, mode: Mode = Mode.DEFAULT) {
        session?.let { throw IllegalStateException("Tape '${it.name}' is still inserted; eject() it first") }
        requireValidName(name)
        val resolved = resolveMode(mode)
        // RECORD starts from an empty tape, so the old file isn't read. That way a tape that no longer parses
        // (a merge conflict, a bad hand edit) can still be recorded over.
        val text = if (resolved == Mode.PASSTHROUGH || resolved == Mode.RECORD) null else storage.read(name)
        val interactions = try {
            text?.let { TapeCodec.decode(it) } ?: ArrayList()
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Can't read tape '$name' (${storage.describe(name)}): ${e.message}", e)
        }
        session = TapeSession(name, resolved, storage, matchers, replayOrder, interactions, existed = text != null)
    }

    /** Stops using the current tape. Recorded interactions are already on disk; this does nothing if no tape is in. */
    @Synchronized
    public fun eject() {
        session = null
    }

    /** Inserts [name], runs [block] and ejects the tape, even if [block] throws. */
    @JvmSynthetic
    public inline fun <T> withTape(name: String, mode: Mode = Mode.DEFAULT, block: () -> T): T {
        insert(name, mode)
        try {
            return block()
        } finally {
            eject()
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val session = session
            ?: throw OkCassetteException("No tape inserted. Call OkCassette.insert() before making requests.")
        if (chain.connection() != null) {
            throw OkCassetteException("OkCassette must be added with addInterceptor(), not addNetworkInterceptor().")
        }
        val original = chain.request()
        if (session.mode == Mode.PASSTHROUGH) return chain.proceed(original)

        var networkRequest = original
        var bodyBytes: ByteString? = null
        var headers = original.headers
        val body = original.body
        if (body != null) {
            if (body.isDuplex()) throw OkCassetteException("Duplex request bodies can't be recorded: ${original.url}")
            val buffer = Buffer()
            body.writeTo(buffer)
            bodyBytes = buffer.readByteString()
            val contentType = body.contentType()
            networkRequest = original.newBuilder().method(original.method, bodyBytes.toRequestBody(contentType)).build()
            if (contentType != null && headers["Content-Type"] == null) {
                headers = headers.newBuilder().add("Content-Type", contentType.toString()).build()
            }
        }
        val tapeRequest = filterRequest(TapeRequest(original.method, original.url, headers, bodyBytes))

        return when (session.mode) {
            Mode.REPLAY -> {
                val hit = session.lookup(tapeRequest) ?: throw NoMatchException(session.describeMiss(tapeRequest))
                replay(hit.response, original)
            }
            Mode.RECORD_NEW -> {
                val hit = session.lookup(tapeRequest)
                if (hit != null) replay(hit.response, original) else record(chain, session, networkRequest, tapeRequest)
            }
            else -> record(chain, session, networkRequest, tapeRequest)
        }
    }

    private fun record(chain: Interceptor.Chain, session: TapeSession, request: Request, tapeRequest: TapeRequest): Response {
        val response = chain.proceed(request)
        val contentType = response.body.contentType()
        val bytes = response.body.use { it.source().readByteString() }
        var tapeResponse = TapeResponse(response.code, response.message, response.protocol, response.headers, bytes)
        tapeResponse = tapeResponse.copy(headers = redactHeaders(tapeResponse.headers))
        for (filter in responseFilters) tapeResponse = filter.filter(tapeResponse)
        tapeResponse = fixContentLength(tapeResponse, bytes.size)
        session.record(Interaction(tapeRequest, tapeResponse))
        return response.newBuilder().body(bytes.toResponseBody(contentType)).build()
    }

    /**
     * A response filter that changed the body leaves a stale Content-Length. Update it to the tape's body size, but
     * only while it still states the original size, so a length the filter set itself is kept.
     */
    private fun fixContentLength(response: TapeResponse, originalSize: Int): TapeResponse {
        val size = response.body.size
        if (size == originalSize) return response
        val values = response.headers.values("Content-Length")
        if (values.isEmpty() || values.any { it.trim() != originalSize.toString() }) return response
        return response.copy(headers = response.headers.newBuilder().set("Content-Length", size.toString()).build())
    }

    private fun replay(recorded: TapeResponse, request: Request): Response {
        val now = System.currentTimeMillis()
        val contentType = recorded.headers["Content-Type"]?.toMediaTypeOrNull()
        return Response.Builder()
            .request(request)
            .protocol(recorded.protocol)
            .code(recorded.code)
            .message(recorded.message)
            .headers(recorded.headers)
            .body(recorded.body.toResponseBody(contentType))
            .sentRequestAtMillis(now)
            .receivedResponseAtMillis(now)
            .build()
    }

    private fun filterRequest(request: TapeRequest): TapeRequest {
        var result = request.copy(url = redactUrl(request.url), headers = redactHeaders(request.headers))
        for (filter in requestFilters) result = filter.filter(result)
        return result
    }

    private fun redactHeaders(headers: Headers): Headers {
        if (redactedHeaders.isEmpty() || headers.names().none { it.lowercase() in redactedHeaders }) return headers
        val builder = Headers.Builder()
        for ((name, value) in headers) {
            builder.addUnsafeNonAscii(name, if (name.lowercase() in redactedHeaders) REDACTED else value)
        }
        return builder.build()
    }

    private fun redactUrl(url: HttpUrl): HttpUrl {
        if (redactedQueryParameters.isEmpty() || url.querySize == 0) return url
        if (url.queryParameterNames.none { it in redactedQueryParameters }) return url
        val builder = url.newBuilder().query(null)
        for (i in 0 until url.querySize) {
            val name = url.queryParameterName(i)
            val value = url.queryParameterValue(i)
            builder.addQueryParameter(name, if (name in redactedQueryParameters && value != null) REDACTED else value)
        }
        return builder.build()
    }

    private fun resolveMode(mode: Mode): Mode {
        if (mode != Mode.DEFAULT) return mode
        val override = System.getProperty(MODE_PROPERTY)?.takeIf { it.isNotBlank() }
        return override?.let { Mode.parse(it) } ?: defaultMode
    }

    private fun requireValidName(name: String) {
        val segments = name.split('/')
        require(name.isNotEmpty() && segments.all { it.isNotEmpty() && it != "." && it != ".." && NAME_SEGMENT.matches(it) }) {
            "Invalid tape name '$name'. Use letters, digits, '.', '_', '-' and '/' between parts."
        }
    }

    /** Configures an [OkCassette]. */
    public class Builder {
        internal var storage: TapeStorage? = null
        internal var mode: Mode = Mode.REPLAY
        internal val matchers: MutableList<RequestMatcher> = Matchers.DEFAULT.toMutableList()
        internal var replayOrder: ReplayOrder = ReplayOrder.SEQUENTIAL
        internal val redactedHeaders: MutableSet<String> = DEFAULT_REDACTED_HEADERS.toMutableSet()
        internal val redactedQueryParameters: MutableSet<String> = mutableSetOf()
        internal val requestFilters: MutableList<RequestFilter> = mutableListOf()
        internal val responseFilters: MutableList<ResponseFilter> = mutableListOf()

        /** Stores tapes as `<name>.json` under [dir]. Shortcut for `storage(TapeStorage.directory(dir))`. */
        public fun tapeRoot(dir: File): Builder = apply { storage = TapeStorage.directory(dir) }

        public fun storage(storage: TapeStorage): Builder = apply { this.storage = storage }

        /** Mode used when a tape is inserted with [Mode.DEFAULT]. Defaults to [Mode.REPLAY]. */
        public fun mode(mode: Mode): Builder = apply {
            require(mode != Mode.DEFAULT) { "Pick a concrete mode" }
            this.mode = mode
        }

        /** Replaces the matchers. Defaults to [Matchers.method] and [Matchers.url]. */
        public fun matchers(vararg matchers: RequestMatcher): Builder = matchers(matchers.toList())

        public fun matchers(matchers: List<RequestMatcher>): Builder = apply {
            require(matchers.isNotEmpty()) { "At least one matcher is required" }
            this.matchers.clear()
            this.matchers += matchers
        }

        /** Defaults to [ReplayOrder.SEQUENTIAL]. */
        public fun replayOrder(order: ReplayOrder): Builder = apply { replayOrder = order }

        /**
         * Headers whose values are replaced with `REDACTED` on the tape, case-insensitive. Applies to request and
         * response headers. Authorization, Proxy-Authorization, Cookie, Set-Cookie, X-Api-Key and the Cloudflare
         * Access headers are redacted by default.
         */
        public fun redactHeaders(vararg names: String): Builder = apply { names.mapTo(redactedHeaders) { it.lowercase() } }

        /** Removes headers from the redaction list, including the defaults. */
        public fun keepHeaders(vararg names: String): Builder = apply { names.forEach { redactedHeaders -= it.lowercase() } }

        /** Query parameters whose values are replaced with `REDACTED`, case-sensitive. */
        public fun redactQueryParameters(vararg names: String): Builder = apply { redactedQueryParameters += names }

        /** Runs after redaction on every request, before matching and recording. Filters run in the order added. */
        public fun filterRequests(filter: RequestFilter): Builder = apply { requestFilters += filter }

        /** Runs after redaction on every response before it is recorded. Filters run in the order added. */
        public fun filterResponses(filter: ResponseFilter): Builder = apply { responseFilters += filter }

        public fun build(): OkCassette = OkCassette(this)
    }

    public companion object {
        /** System property that overrides the default mode, for example `-Dokcassette.mode=record`. */
        public const val MODE_PROPERTY: String = "okcassette.mode"

        /** Value written in place of redacted headers and query parameters. */
        public const val REDACTED: String = "REDACTED"

        /** Headers redacted unless removed with [Builder.keepHeaders]. Lowercase. */
        @JvmField
        public val DEFAULT_REDACTED_HEADERS: Set<String> = setOf(
            "authorization",
            "proxy-authorization",
            "cookie",
            "set-cookie",
            "x-api-key",
            "cf-access-client-id",
            "cf-access-client-secret",
            "cf-access-jwt-assertion",
            "cf-access-token",
        )

        private val NAME_SEGMENT = Regex("[A-Za-z0-9._-]+")
    }
}
