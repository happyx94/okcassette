package io.github.happyx94.okcassette.junit5

import io.github.happyx94.okcassette.OkCassette
import io.github.happyx94.okcassette.Tape
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.platform.commons.support.AnnotationSupport

/**
 * Inserts the tape named by [Tape] before each test and ejects it afterwards.
 *
 * ```
 * @RegisterExtension
 * val tapes = OkCassetteExtension(cassette)
 *
 * @Test
 * @Tape("github/user")
 * fun loadsUser() { ... }
 * ```
 *
 * Tests without [Tape] on the method, its class or an enclosing class run with no tape inserted.
 * Repeated and parameterized invocations get their own tape, `name-1`, `name-2` and so on, unless [Tape.value]
 * is set.
 *
 * Register it on an instance field so each test gets its own cassette. A cassette shared through a static field
 * can't serve tests that run in parallel.
 */
public class OkCassetteExtension(private val cassette: OkCassette) : BeforeEachCallback, AfterEachCallback {
    override fun beforeEach(context: ExtensionContext) {
        val method = context.requiredTestMethod
        val testClass = context.requiredTestClass
        val tape = AnnotationSupport.findAnnotation(method, Tape::class.java).orElse(null)
            ?: classAnnotation(testClass)
            ?: return
        val name = tape.value.ifEmpty { defaultName(testClass, method.name, invocationIndex(context)) }
        cassette.insert(name, tape.mode)
        context.getStore(NAMESPACE).put(INSERTED, true)
    }

    override fun afterEach(context: ExtensionContext) {
        if (context.getStore(NAMESPACE).remove(INSERTED) != null) cassette.eject()
    }

    private fun classAnnotation(testClass: Class<*>): Tape? {
        var c: Class<*>? = testClass
        while (c != null) {
            AnnotationSupport.findAnnotation(c, Tape::class.java).orElse(null)?.let { return it }
            c = c.enclosingClass
        }
        return null
    }

    private fun invocationIndex(context: ExtensionContext): String? {
        val last = context.uniqueId.substringAfterLast("/[", "")
        if (!last.startsWith("test-template-invocation:")) return null
        return last.substringAfter(":#").removeSuffix("]").takeIf { it.isNotEmpty() }
    }

    private fun defaultName(testClass: Class<*>, method: String, index: String?): String {
        val classes = generateSequence(testClass) { it.enclosingClass }.toList().asReversed()
        val base = (classes.map { sanitize(it.simpleName) } + sanitize(method)).joinToString("/")
        return if (index == null) base else "$base-${sanitize(index)}"
    }

    private fun sanitize(part: String): String = part.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "_" }

    private companion object {
        val NAMESPACE: ExtensionContext.Namespace = ExtensionContext.Namespace.create(OkCassetteExtension::class.java)
        const val INSERTED = "inserted"
    }
}
