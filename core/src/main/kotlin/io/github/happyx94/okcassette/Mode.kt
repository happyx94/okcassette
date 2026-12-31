package io.github.happyx94.okcassette

/** What [OkCassette] does with requests while a tape is inserted. */
public enum class Mode {
    /**
     * Use the cassette's default mode. Only meaningful for [OkCassette.insert] and [Tape]; the default
     * can be overridden for a whole test run with the `okcassette.mode` system property.
     */
    DEFAULT,

    /**
     * Send every request to the network and write the tape from scratch. The existing tape isn't read, so one that
     * no longer parses can be recorded over. The file is replaced on the first request.
     */
    RECORD,

    /** Never touch the network. Requests without a matching interaction fail with [NoMatchException]. */
    REPLAY,

    /** Replay matching interactions; send the rest to the network and append them to the tape. */
    RECORD_NEW,

    /** Ignore the tape and send everything to the network. Nothing is read or written. */
    PASSTHROUGH,
    ;

    internal companion object {
        fun parse(value: String): Mode {
            val normalized = value.trim().uppercase().replace('-', '_')
            val mode = entries.firstOrNull { it.name == normalized && it != DEFAULT }
            requireNotNull(mode) {
                "Unknown okcassette mode '$value'. Use one of: record, replay, record_new, passthrough."
            }
            return mode
        }
    }
}

/** How repeated requests that match the same recorded interactions are answered on replay. */
public enum class ReplayOrder {
    /**
     * Matching interactions are used in the order they were recorded, each once. When they run out, the last one
     * keeps being returned in [Mode.REPLAY]; in [Mode.RECORD_NEW] the request is recorded as a new interaction.
     */
    SEQUENTIAL,

    /** Like [SEQUENTIAL], but a request fails once every matching interaction has been used. */
    SEQUENTIAL_STRICT,

    /** Always answer with the first matching interaction. */
    FIRST_MATCH,
}
