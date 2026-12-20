package io.github.happyx94.okcassette.junit4

import io.github.happyx94.okcassette.OkCassette
import io.github.happyx94.okcassette.Tape
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Inserts the tape named by [Tape] around each test and ejects it afterwards.
 *
 * ```
 * @get:Rule
 * val tapes = OkCassetteRule(cassette)
 *
 * @Test
 * @Tape("github/user")
 * fun loadsUser() { ... }
 * ```
 *
 * Tests without [Tape] on the method or class run with no tape inserted. The default name is
 * `ClassName/methodName`.
 */
public class OkCassetteRule(private val cassette: OkCassette) : TestRule {
    override fun apply(base: Statement, description: Description): Statement {
        val tape = description.getAnnotation(Tape::class.java)
            ?: description.testClass?.getAnnotation(Tape::class.java)
            ?: return base
        val name = tape.value.ifEmpty { defaultName(description) }
        return object : Statement() {
            override fun evaluate() {
                cassette.insert(name, tape.mode)
                try {
                    base.evaluate()
                } finally {
                    cassette.eject()
                }
            }
        }
    }

    private fun defaultName(description: Description): String {
        val className = description.testClass?.simpleName ?: description.className.substringAfterLast('.')
        return "${sanitize(className)}/${sanitize(description.methodName ?: "test")}"
    }

    private fun sanitize(part: String): String = part.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "_" }
}
