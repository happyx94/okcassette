package io.github.happyx94.okcassette

import okio.ByteString

/**
 * Decides whether a recorded request answers an incoming one. A recorded interaction is used only when every
 * configured matcher returns true. Both requests have already gone through redaction and request filters.
 */
public fun interface RequestMatcher {
    public fun matches(recorded: TapeRequest, actual: TapeRequest): Boolean
}

/** Built-in matchers. The default is [method] plus [url]. */
public object Matchers {
    /** HTTP method, case-insensitive. */
    @JvmField
    public val method: RequestMatcher = named("method") { r, a -> r.method.equals(a.method, ignoreCase = true) }

    /** The full URL including query, in order. */
    @JvmField
    public val url: RequestMatcher = named("url") { r, a -> r.url == a.url }

    /** Scheme, host and port. */
    @JvmField
    public val host: RequestMatcher =
        named("host") { r, a -> r.url.scheme == a.url.scheme && r.url.host == a.url.host && r.url.port == a.url.port }

    /** Encoded path, without the query. */
    @JvmField
    public val path: RequestMatcher = named("path") { r, a -> r.url.encodedPath == a.url.encodedPath }

    /** Query parameters, ignoring their order. */
    @JvmField
    public val query: RequestMatcher = named("query") { r, a -> queryPairs(r) == queryPairs(a) }

    /** Request body bytes. A missing body and an empty body are equal. */
    @JvmField
    public val body: RequestMatcher = named("body") { r, a -> (r.body ?: ByteString.EMPTY) == (a.body ?: ByteString.EMPTY) }

    /** The default set: [method] and [url]. */
    @JvmField
    public val DEFAULT: List<RequestMatcher> = listOf(method, url)

    /** All values of header [name], in order. Redacted headers compare as equal. */
    @JvmStatic
    public fun header(name: String): RequestMatcher =
        named("header($name)") { r, a -> r.headers.values(name) == a.headers.values(name) }

    /** All values of query parameter [name], in order. */
    @JvmStatic
    public fun queryParameter(name: String): RequestMatcher =
        named("queryParameter($name)") { r, a -> r.url.queryParameterValues(name) == a.url.queryParameterValues(name) }

    /** Wraps [matcher] so it shows up as [name] in mismatch messages. */
    @JvmStatic
    public fun named(name: String, matcher: RequestMatcher): RequestMatcher = NamedMatcher(name, matcher)

    private fun queryPairs(request: TapeRequest): List<Pair<String, String?>> {
        val url = request.url
        return (0 until url.querySize)
            .map { url.queryParameterName(it) to url.queryParameterValue(it) }
            .sortedWith(compareBy({ it.first }, { it.second ?: "" }))
    }

    private class NamedMatcher(private val name: String, private val delegate: RequestMatcher) : RequestMatcher {
        override fun matches(recorded: TapeRequest, actual: TapeRequest): Boolean = delegate.matches(recorded, actual)

        override fun toString(): String = name
    }
}
