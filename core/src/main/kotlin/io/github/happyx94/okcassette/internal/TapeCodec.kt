package io.github.happyx94.okcassette.internal

import io.github.happyx94.okcassette.Interaction
import io.github.happyx94.okcassette.TapeRequest
import io.github.happyx94.okcassette.TapeResponse
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Tape file format, version 1:
 *
 * ```
 * { "okcassette": 1, "interactions": [ { "request": {...}, "response": {...} } ] }
 * ```
 *
 * Headers are `"Name: value"` strings in order. Bodies that are valid UTF-8 text are stored as `"body"`,
 * everything else as `"bodyBase64"`.
 */
internal object TapeCodec {
    const val VERSION = 1

    fun encode(interactions: List<Interaction>): String =
        Json.write(
            linkedMapOf(
                "okcassette" to VERSION,
                "interactions" to interactions.map { encodeInteraction(it) },
            ),
        )

    fun decode(text: String): MutableList<Interaction> {
        // Some editors save UTF-8 with a byte order mark; it isn't part of the JSON.
        val root = Json.parse(text.removePrefix("\uFEFF")) as? Map<*, *>
            ?: throw IllegalArgumentException("Tape root must be an object")
        val version = (root["okcassette"] as? Long)?.toInt()
        require(version == VERSION) { "Unsupported tape version ${root["okcassette"]}; expected \"okcassette\": $VERSION" }
        val list = root["interactions"] as? List<*> ?: throw IllegalArgumentException("Missing \"interactions\" array")
        return list.mapIndexedTo(ArrayList()) { i, item ->
            val obj = item as? Map<*, *> ?: throw IllegalArgumentException("interactions[$i] must be an object")
            Interaction(
                decodeRequest(obj["request"] as? Map<*, *>, "interactions[$i].request"),
                decodeResponse(obj["response"] as? Map<*, *>, "interactions[$i].response"),
            )
        }
    }

    private fun encodeInteraction(i: Interaction): Map<String, Any?> {
        val request = linkedMapOf<String, Any?>(
            "method" to i.request.method,
            "url" to i.request.url.toString(),
            "headers" to encodeHeaders(i.request.headers),
        )
        i.request.body?.let { putBody(request, it, i.request.headers) }
        val response = linkedMapOf<String, Any?>(
            "code" to i.response.code,
            "message" to i.response.message,
            "protocol" to i.response.protocol.toString(),
            "headers" to encodeHeaders(i.response.headers),
        )
        putBody(response, i.response.body, i.response.headers)
        return linkedMapOf("request" to request, "response" to response)
    }

    private fun encodeHeaders(headers: Headers): List<String> = headers.map { (name, value) -> "$name: $value" }

    private fun putBody(target: MutableMap<String, Any?>, body: ByteString, headers: Headers) {
        val text = textOrNull(body, headers["Content-Type"]?.toMediaTypeOrNull())
        if (text != null) target["body"] = text else target["bodyBase64"] = body.base64()
    }

    private fun decodeRequest(obj: Map<*, *>?, where: String): TapeRequest {
        obj ?: throw IllegalArgumentException("$where must be an object")
        val method = obj["method"] as? String ?: throw IllegalArgumentException("$where.method is missing")
        val urlText = obj["url"] as? String ?: throw IllegalArgumentException("$where.url is missing")
        val url = urlText.toHttpUrlOrNull() ?: throw IllegalArgumentException("$where.url is not a valid http(s) URL")
        return TapeRequest(method, url, decodeHeaders(obj["headers"], "$where.headers"), decodeBody(obj, where))
    }

    private fun decodeResponse(obj: Map<*, *>?, where: String): TapeResponse {
        obj ?: throw IllegalArgumentException("$where must be an object")
        val code = (obj["code"] as? Long)?.toInt() ?: throw IllegalArgumentException("$where.code is missing")
        val protocol = (obj["protocol"] as? String)?.let { Protocol.get(it) } ?: Protocol.HTTP_1_1
        return TapeResponse(
            code = code,
            message = obj["message"] as? String ?: "",
            protocol = protocol,
            headers = decodeHeaders(obj["headers"], "$where.headers"),
            body = decodeBody(obj, where) ?: ByteString.EMPTY,
        )
    }

    private fun decodeHeaders(value: Any?, where: String): Headers {
        val builder = Headers.Builder()
        val list = value as? List<*> ?: return builder.build()
        list.forEachIndexed { i, line ->
            val s = line as? String ?: throw IllegalArgumentException("$where[$i] must be a string")
            val colon = s.indexOf(':')
            require(colon > 0) { "$where[$i] must look like \"Name: value\"" }
            builder.addUnsafeNonAscii(s.substring(0, colon).trim(), s.substring(colon + 1).trim())
        }
        return builder.build()
    }

    private fun decodeBody(obj: Map<*, *>, where: String): ByteString? {
        (obj["body"] as? String)?.let { return it.encodeUtf8() }
        (obj["bodyBase64"] as? String)?.let {
            return it.decodeBase64() ?: throw IllegalArgumentException("$where.bodyBase64 is not valid base64")
        }
        return null
    }

    private val textSubtypes = setOf(
        "json", "xml", "javascript", "x-javascript", "ecmascript", "x-www-form-urlencoded", "graphql",
        "x-ndjson", "csv", "yaml", "x-yaml", "html", "plain", "problem+json",
    )

    /** Returns the body as a string if it should be stored as text, so that encoding it again gives the same bytes. */
    internal fun textOrNull(body: ByteString, contentType: MediaType?): String? {
        if (body.size == 0) return ""
        val textual = contentType == null ||
            contentType.type == "text" ||
            contentType.subtype in textSubtypes ||
            contentType.subtype.endsWith("+json") ||
            contentType.subtype.endsWith("+xml")
        if (!textual) return null
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        // Without a content type, only call it text when it has no control characters besides whitespace.
        val allowControl = contentType != null
        for (c in text) {
            if (c == '\u0000') return null
            if (!allowControl && c < ' ' && c != '\n' && c != '\r' && c != '\t') return null
        }
        return text
    }
}
