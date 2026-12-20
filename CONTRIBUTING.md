# Contributing

Keep changes small and focused.

- Bugs and ideas: open an issue with what you expected, what happened, and your OkHttp / JDK / Android versions.
  Attach the smallest tape that shows it, with secrets removed.
- Pull requests: one topic per PR, with tests (core tests use OkHttp's MockWebServer). Run `./gradlew build`
  before pushing.
- Style: Kotlin official code style, explicit API mode. Public API changes need KDoc and a CHANGELOG entry.
- Security issues: see [SECURITY.md](SECURITY.md).

By contributing you agree that your contribution is licensed under the Apache License 2.0.
