package io.github.happyx94.okcassette

import java.io.File
import java.io.IOException

/** Where tapes are read from and written to. Tape names use `/` as a separator and have no extension. */
public interface TapeStorage {
    /** Returns the tape's content, or null if it doesn't exist. */
    public fun read(name: String): String?

    /** Writes the tape. Read-only storage throws [UnsupportedOperationException]. */
    public fun write(name: String, content: String)

    /** Human-readable location of a tape, used in error messages. */
    public fun describe(name: String): String = name

    public companion object {
        /**
         * Tapes as `<name>.json` files under [dir]. Gradle runs tests from the module directory, so
         * `File("src/test/resources/tapes")` keeps tapes next to the tests and on the test classpath.
         */
        @JvmStatic
        public fun directory(dir: File): TapeStorage = DirectoryStorage(dir)

        /**
         * Read-only tapes from the classpath, as `<root>/<name>.json` resources. Useful on Android, where
         * resources under `src/test/resources` or `src/androidTest/resources` are packaged with the tests.
         */
        @JvmStatic
        @JvmOverloads
        public fun classpath(root: String = "tapes", classLoader: ClassLoader? = null): TapeStorage =
            ClasspathStorage(root.trim('/'), classLoader)
    }
}

private class DirectoryStorage(private val dir: File) : TapeStorage {
    private fun file(name: String) = File(dir, "$name.json")

    override fun read(name: String): String? {
        val file = file(name)
        return if (file.isFile) file.readText(Charsets.UTF_8) else null
    }

    override fun write(name: String, content: String) {
        val file = file(name)
        val parent = file.absoluteFile.parentFile
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Can't create directory $parent")
        val tmp = File(parent, ".${file.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            // Some platforms don't replace an existing file on rename.
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw IOException("Can't write tape $file")
            }
        }
    }

    override fun describe(name: String): String = file(name).path

    override fun toString(): String = "TapeStorage.directory(${dir.path})"
}

private class ClasspathStorage(private val root: String, private val classLoader: ClassLoader?) : TapeStorage {
    private fun path(name: String) = if (root.isEmpty()) "$name.json" else "$root/$name.json"

    override fun read(name: String): String? {
        val loader = classLoader ?: Thread.currentThread().contextClassLoader ?: TapeStorage::class.java.classLoader
        val stream = loader.getResourceAsStream(path(name)) ?: return null
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    override fun write(name: String, content: String): Unit =
        throw UnsupportedOperationException("Classpath tape storage is read-only")

    override fun describe(name: String): String = "classpath:${path(name)}"

    override fun toString(): String = "TapeStorage.classpath($root)"
}
