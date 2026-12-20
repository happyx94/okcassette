package io.github.happyx94.okcassette

import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Protocol
import okio.ByteString

/** A request as stored on a tape. [body] is null when the request had no body. */
public data class TapeRequest(
    val method: String,
    val url: HttpUrl,
    val headers: Headers,
    val body: ByteString?,
)

/** A response as stored on a tape. The body is always fully buffered. */
public data class TapeResponse(
    val code: Int,
    val message: String,
    val protocol: Protocol,
    val headers: Headers,
    val body: ByteString,
)

/** One recorded request and its response. */
public data class Interaction(
    val request: TapeRequest,
    val response: TapeResponse,
)

/** Rewrites a request before it is matched or recorded. Use it to scrub secrets or unstable values. */
public fun interface RequestFilter {
    public fun filter(request: TapeRequest): TapeRequest
}

/** Rewrites a response before it is written to the tape. The live response returned to the caller is unchanged. */
public fun interface ResponseFilter {
    public fun filter(response: TapeResponse): TapeResponse
}
