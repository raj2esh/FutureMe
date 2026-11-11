package app.futureme.data.files

import java.io.File

/** Private directory holding encrypted attachment files. Never in shared storage. */
class Vault(val dir: File) {
    init { dir.mkdirs() }

    fun file(name: String): File {
        require(name.matches(Regex("[A-Za-z0-9-]{8,64}\\.fme"))) { "bad vault name" }
        return File(dir, name)
    }

    fun temp(name: String): File = File(dir, "$name.part")

    fun delete(name: String) {
        runCatching { file(name).delete() }
        runCatching { temp(name).delete() }
    }

    /** Removes files that no database row references (e.g. left behind by a crash mid-write). Returns count removed. */
    fun sweep(keep: Set<String>): Int {
        var n = 0
        dir.listFiles()?.forEach { f ->
            val base = f.name.removeSuffix(".part")
            if (f.name.endsWith(".part") || base !in keep) { if (f.delete()) n++ }
        }
        return n
    }

    fun deleteAll() { dir.listFiles()?.forEach { it.delete() } }
}
