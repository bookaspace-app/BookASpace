package app.bookaspace.fbs.testing

import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.streams.asSequence

/**
 * Finds tests that JUnit would silently not run. JUnit Jupiter ignores a `@Test` method that returns a value (it reports nothing, the method is simply
 * not a test), and in Kotlin `fun x() = runBlocking { ... }` returns whatever its last expression is. Such a test passes by never running, so each
 * module has a test that asks this class about its own compiled test classes (`NoUnrunTestsTests`).
 *
 * The annotations are matched by name, so that this needs no dependency on JUnit's API.
 */
object UnrunTests {
    /** The annotations of a method that JUnit runs as a test, and ignores when it returns a value. */
    private val testAnnotations = setOf(
        "org.junit.jupiter.api.Test",
        "org.junit.jupiter.params.ParameterizedTest",
        "org.junit.jupiter.api.RepeatedTest",
    )

    /** What [scan] found out about the compiled test classes of a module. */
    class Result(
        /** How many test methods there are, which a caller checks is not zero (a scan that looked at nothing proves nothing). */
        val testMethods: Int,
        /** `Class.method` of every test method that returns something other than `void`, and what it returns. */
        val offenders: List<String>,
    )

    /**
     * Looks at every class in the directory of compiled classes that [anchor] was loaded from, which is the module's test classes when [anchor] is
     * one of its test classes.
     */
    fun scan(anchor: Class<*>): Result {
        val root = classesDirectory(anchor)
        val loader = anchor.classLoader
        var tests = 0
        val offenders = sortedSetOf<String>()
        Files.walk(root).use { paths ->
            for (file in paths.asSequence().filter { it.toString().endsWith(".class") }) {
                val name = root.relativize(file).toString().removeSuffix(".class").replace(File.separatorChar, '.')
                if (name.endsWith("module-info") || name.endsWith("package-info")) continue
                val type = Class.forName(name, false, loader)
                for (method in type.declaredMethods.filter(::isTest)) {
                    tests++
                    if (method.returnType != Void.TYPE) {
                        offenders += "${type.name}.${method.name} returns ${method.returnType.kotlinName()}, so JUnit does not run it: make it `: Unit`, or put `runBlocking { }` in a block body"
                    }
                }
            }
        }
        return Result(tests, offenders.toList())
    }

    private fun isTest(method: Method): Boolean =
        !Modifier.isPrivate(method.modifiers) &&
            method.declaredAnnotations.any { it.annotationClass.java.name in testAnnotations }

    private fun Class<*>.kotlinName(): String = if (this == Any::class.java) "Object" else name

    private fun classesDirectory(anchor: Class<*>): Path {
        val location = checkNotNull(anchor.protectionDomain?.codeSource?.location) { "${anchor.name} has no code source" }
        val path = try {
            Paths.get(location.toURI())
        } catch (e: URISyntaxException) {
            throw IllegalStateException("Not a path: $location", e)
        }
        check(Files.isDirectory(path)) { "${anchor.name} was not loaded from a directory of classes: $path" }
        return path
    }
}
