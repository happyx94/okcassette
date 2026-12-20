package io.github.happyx94.okcassette

import java.io.IOException

/**
 * Thrown from the interceptor when okcassette can't serve a request. It is an [IOException] so OkHttp reports it
 * through `Call.execute()` or `Callback.onFailure()` instead of crashing a dispatcher thread.
 */
public open class OkCassetteException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Thrown when no recorded interaction matches a request and the mode doesn't allow going to the network. */
public class NoMatchException(message: String) : OkCassetteException(message)
