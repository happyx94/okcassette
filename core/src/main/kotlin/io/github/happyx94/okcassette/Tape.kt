package io.github.happyx94.okcassette

import java.lang.annotation.Inherited

/**
 * Selects the tape for a test when used with the JUnit 5 extension or the JUnit 4 rule.
 *
 * On a method it applies to that test. On a class it applies to every test in the class: with an empty [value]
 * each test gets its own tape named `ClassName/methodName`, with a [value] all tests share that tape.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@Inherited
public annotation class Tape(
    /** Tape name, for example `github/user`. Empty means `ClassName/methodName`. */
    val value: String = "",
    /** Mode for this tape. [Mode.DEFAULT] uses the cassette's default. */
    val mode: Mode = Mode.DEFAULT,
)
