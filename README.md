# okcassette

Record OkHttp traffic to a file once, replay it in JVM and Android tests.

okcassette by Lu Labs, maintained by [@happyx94](https://github.com/happyx94).

It's an OkHttp interceptor. In record mode requests go to the real server and each request/response pair is
written to a tape (a small JSON file). In replay mode the same requests are answered from the tape, so tests run
offline, fast and the same every time. Built for OkHttp 5, as a successor to Airbnb's
[OkReplay](https://github.com/airbnb/okreplay), which hasn't been updated since 2022.

## Install

```kotlin
dependencies {
    testImplementation("io.github.happyx94:okcassette-core:0.1.0")
    // pick one, optional:
    testImplementation("io.github.happyx94:okcassette-junit5:0.1.0")
    testImplementation("io.github.happyx94:okcassette-junit4:0.1.0")
}
```

Requires OkHttp 5.x and Java 11+ (Android works). Core has no dependencies besides OkHttp.

## Usage

```kotlin
val cassette = OkCassette.Builder()
    .tapeRoot(File("src/test/resources/tapes"))
    .build()

val client = OkHttpClient.Builder()
    .addInterceptor(cassette) // application interceptor, ideally the last one
    .build()

cassette.withTape("github/user", Mode.RECORD_NEW) {
    client.newCall(Request.Builder().url("https://api.example.com/user").build()).execute()
}
```

The first run hits the network and writes `src/test/resources/tapes/github/user.json`. Later runs replay it.
Commit the tape. Switch to `Mode.REPLAY` (the default) once it's recorded, so a missing tape fails instead of
quietly going online.

### Modes

| Mode | Network | Tape |
| --- | --- | --- |
| `REPLAY` (default) | never | read; unmatched requests throw `NoMatchException` |
| `RECORD_NEW` | only for unmatched requests | read, new interactions appended |
| `RECORD` | always | rewritten from scratch on the first request |
| `PASSTHROUGH` | always | not touched |

Re-record everything without touching code: run tests with `-Dokcassette.mode=record`. It applies to tapes
inserted with `Mode.DEFAULT` (also the default for `@Tape`). With Gradle:

```kotlin
tasks.test {
    systemProperty("okcassette.mode", providers.gradleProperty("okcassette.mode").getOrElse(""))
}
```

### JUnit 5

```kotlin
class UserApiTest {
    private val cassette = OkCassette.Builder().tapeRoot(File("src/test/resources/tapes")).build()

    @JvmField
    @RegisterExtension
    val tapes = OkCassetteExtension(cassette)

    @Test
    @Tape("github/user")
    fun loadsUser() { /* calls through a client that has the cassette */ }

    @Test
    @Tape(mode = Mode.RECORD_NEW) // tape name: UserApiTest/loadsRepos
    fun loadsRepos() { }
}
```

`@Tape` on a class applies to every test in it. JUnit 4 works the same with `@get:Rule val tapes = OkCassetteRule(cassette)`.

### Matching

A recorded interaction answers a request when all matchers agree. Default: method and full URL.

```kotlin
OkCassette.Builder()
    .matchers(Matchers.method, Matchers.path, Matchers.query, Matchers.body, Matchers.header("Accept"))
    .matchers(Matchers.method, Matchers.named("same-op") { recorded, actual -> /* your rule */ true })
```

Built in: `method`, `url`, `host`, `path`, `query` (any order), `body`, `header(name)`, `queryParameter(name)`.

Identical requests that were recorded several times (polling, retries) replay in recorded order. After the last
one the last response repeats. `ReplayOrder.SEQUENTIAL_STRICT` fails instead, `ReplayOrder.FIRST_MATCH` always
uses the first.

When nothing matches, the error lists what's on the tape and which matcher failed:

```
No recorded interaction on tape 'github/user' matches
  POST https://api.example.com/user
Mode: REPLAY, matchers: method, url
Tape has 1 interaction(s):
  #1 GET https://api.example.com/user  (differs: method)
Use Mode.RECORD_NEW to add the request to the tape.
```

### Keeping secrets off tapes

These headers are written as `REDACTED`, in requests and responses: `Authorization`, `Proxy-Authorization`,
`Cookie`, `Set-Cookie`, `X-Api-Key`, `Cf-Access-Client-Id`, `Cf-Access-Client-Secret`, `Cf-Access-Jwt-Assertion`,
`Cf-Access-Token`. Redaction happens before matching too, so replay still matches when the real token changes. Replayed
responses carry the redacted values, so a cookie jar won't pick up cookies from a tape.

```kotlin
OkCassette.Builder()
    .redactHeaders("X-Session")
    .redactQueryParameters("api_key")
    .keepHeaders("Cookie") // opt out of a default
    .filterResponses { r -> r.copy(body = scrubTokens(r.body)) } // tape only; the caller gets the real body
```

`filterRequests` runs on every request before it is matched and recorded, so use it for anything unstable
(timestamps, nonces) as well as secrets in bodies.

### Tape format

```json
{
  "okcassette": 1,
  "interactions": [
    {
      "request": {
        "method": "GET",
        "url": "https://api.example.com/users/42",
        "headers": ["Accept: application/json"]
      },
      "response": {
        "code": 200,
        "message": "OK",
        "protocol": "http/1.1",
        "headers": ["Content-Type: application/json"],
        "body": "{\"id\":42,\"name\":\"Grace\"}"
      }
    }
  ]
}
```

JSON rather than YAML so the library ships with no parser dependency (OkReplay pulled in SnakeYAML) and tapes
diff cleanly. UTF-8 text bodies are stored as strings, anything else as `bodyBase64`. Tapes are fine to edit by
hand.

### Android

Plain JVM unit tests work as above. For instrumented tests, put tapes in `src/androidTest/resources/tapes` and
use `TapeStorage.classpath()` to replay them. To record on a device, use
`TapeStorage.directory(context.getExternalFilesDir("tapes")!!)` and pull the files with adb.

## Covered

- record, replay, record-new and passthrough modes, per tape or per test
- matchers for method, URL, host, path, query, headers and body, plus your own
- header and query redaction, request/response filters
- binary bodies, repeated identical requests, readable mismatch errors
- JUnit 5 extension and JUnit 4 rule
- thread-safe; async calls get `NoMatchException` in `onFailure`

## Not covered (yet)

- WebSockets, server-sent events and duplex bodies (responses are buffered whole)
- recording timing or simulated latency
- OkHttp 4. Use OkReplay there.

## Migrating from OkReplay

| OkReplay | okcassette |
| --- | --- |
| `OkReplayInterceptor` + `OkReplayConfig` | `OkCassette.Builder()...build()` (it is the interceptor) |
| `@OkReplay(tape = "x", mode = ...)` | `@Tape("x", mode = ...)` |
| `RecorderRule` / `OkReplayRuleChain` | `OkCassetteRule(cassette)` or `OkCassetteExtension(cassette)` |
| `TapeMode.READ_ONLY` | `Mode.REPLAY` |
| `TapeMode.READ_WRITE` | `Mode.RECORD_NEW` |
| `TapeMode.WRITE_ONLY`, `WRITE_SEQUENTIAL` | `Mode.RECORD` (always keeps request order) |
| `TapeMode.READ_SEQUENTIAL` | `Mode.REPLAY` with `ReplayOrder.SEQUENTIAL_STRICT` (see below) |
| `TapeMode.READ_ONLY_QUIET` | no equivalent; misses throw instead of returning a fake 404 |
| `MatchRules.method, uri, host, path, queryParams, body` | `Matchers.method, url, host, path, query, body` |
| `MatchRules.accept` | `Matchers.header("Accept")` |
| `.yaml` tapes | `.json` tapes (not converted; re-record) |

Differences worth knowing:

- With no tape inserted OkReplay passes requests through; okcassette throws. Use `Mode.PASSTHROUGH` if you want that.
- OkReplay's non-sequential modes always returned the first match. Here identical requests replay in recorded
  order by default; `ReplayOrder.FIRST_MATCH` gives the old behavior.
- `READ_SEQUENTIAL` required the whole tape to be played in order. `SEQUENTIAL_STRICT` only orders requests
  that match the same interactions, so unrelated requests can interleave.

## License

Apache-2.0. See [LICENSE](LICENSE).
