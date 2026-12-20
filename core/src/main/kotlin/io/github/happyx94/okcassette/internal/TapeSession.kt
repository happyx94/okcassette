package io.github.happyx94.okcassette.internal

import io.github.happyx94.okcassette.Interaction
import io.github.happyx94.okcassette.Mode
import io.github.happyx94.okcassette.OkCassetteException
import io.github.happyx94.okcassette.ReplayOrder
import io.github.happyx94.okcassette.RequestMatcher
import io.github.happyx94.okcassette.TapeRequest
import io.github.happyx94.okcassette.TapeStorage

/** State for one inserted tape. All access to the interaction list goes through this object's lock. */
internal class TapeSession(
    val name: String,
    val mode: Mode,
    private val storage: TapeStorage,
    private val matchers: List<RequestMatcher>,
    private val order: ReplayOrder,
    private val interactions: MutableList<Interaction>,
    private val existed: Boolean,
) {
    private val used = HashSet<Int>()
    private var cleared = false

    @Synchronized
    fun lookup(actual: TapeRequest): Interaction? {
        var firstUnused = -1
        var lastMatch = -1
        for (i in interactions.indices) {
            if (!matchesAll(interactions[i].request, actual)) continue
            if (order == ReplayOrder.FIRST_MATCH) return interactions[i]
            if (firstUnused < 0 && i !in used) firstUnused = i
            lastMatch = i
        }
        if (firstUnused >= 0) {
            used += firstUnused
            return interactions[firstUnused]
        }
        if (lastMatch >= 0 && order == ReplayOrder.SEQUENTIAL && mode == Mode.REPLAY) return interactions[lastMatch]
        return null
    }

    @Synchronized
    fun record(interaction: Interaction) {
        if (mode == Mode.RECORD && !cleared) {
            interactions.clear()
            used.clear()
            cleared = true
        }
        interactions += interaction
        used += interactions.lastIndex
        val content = TapeCodec.encode(interactions)
        try {
            storage.write(name, content)
        } catch (e: UnsupportedOperationException) {
            throw OkCassetteException("Can't record tape '$name': ${e.message} (${storage.describe(name)})", e)
        }
    }

    @Synchronized
    fun describeMiss(actual: TapeRequest): String = buildString {
        append("No recorded interaction on tape '").append(name).append("' matches\n  ")
        append(actual.method).append(' ').append(actual.url).append('\n')
        if (!existed && interactions.isEmpty()) {
            append("The tape doesn't exist: ").append(storage.describe(name)).append('\n')
            append("Record it with Mode.RECORD or Mode.RECORD_NEW.")
            return@buildString
        }
        append("Mode: ").append(mode).append(", matchers: ").append(matchers.joinToString()).append('\n')
        var allUsed = 0
        append("Tape has ").append(interactions.size).append(" interaction(s):\n")
        for ((i, recorded) in interactions.withIndex()) {
            val failed = matchers.filter { !it.matches(recorded.request, actual) }
            if (failed.isEmpty()) allUsed++
            if (i < MAX_LISTED) {
                append("  #").append(i + 1).append(' ').append(recorded.request.method).append(' ')
                append(recorded.request.url)
                if (failed.isEmpty()) append("  (matches, already used)") else append("  (differs: ").append(failed.joinToString()).append(')')
                append('\n')
            }
        }
        if (interactions.size > MAX_LISTED) append("  ... ").append(interactions.size - MAX_LISTED).append(" more\n")
        if (allUsed > 0) {
            append("All ").append(allUsed).append(" matching interaction(s) were already used (")
            append(order).append(").\n")
        }
        append("Use Mode.RECORD_NEW to add the request to the tape.")
    }

    private fun matchesAll(recorded: TapeRequest, actual: TapeRequest) = matchers.all { it.matches(recorded, actual) }

    private companion object {
        const val MAX_LISTED = 20
    }
}
