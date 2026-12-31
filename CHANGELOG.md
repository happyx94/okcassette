# Changelog

## Unreleased

- `Mode.RECORD` no longer reads the old tape, so a tape that stopped parsing (merge conflict markers, a bad hand
  edit) can be recorded over instead of failing in `insert()`.
- Tapes saved with a UTF-8 byte order mark load instead of failing with "Unexpected character".
- When a response filter changes the body, the recorded `Content-Length` header is updated to the new size, so
  replayed responses don't claim the original length.

## 0.1.0

First release.

- `OkCassette` interceptor with `RECORD`, `REPLAY`, `RECORD_NEW` and `PASSTHROUGH` modes
- request matchers, sequential replay, readable mismatch errors
- header and query redaction, request/response filters
- JSON tapes with base64 for binary bodies, directory and classpath storage
- `okcassette-junit5` extension and `okcassette-junit4` rule with `@Tape`
