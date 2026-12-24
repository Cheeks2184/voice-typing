package com.voicetyping.update

/**
 * Version-number rules for app updates. Releases are tagged "v1.2.0" on GitHub; the app's
 * own version is its versionName ("1.2.0"). Pure functions, unit-tested in VersionsTest.
 */
object Versions {

    /** "v1.2.3", "1.2", "V1.2.3-beta" → [1, 2, 3] (anything after the numbers is ignored). */
    fun parse(version: String): List<Int>? {
        val core = version.trim().removePrefix("v").removePrefix("V")
            .takeWhile { it.isDigit() || it == '.' }
            .trimEnd('.')
        if (core.isEmpty()) return null
        return core.split('.').map { it.toIntOrNull() ?: return null }
    }

    /** True when [candidate] is a later version than [installed]. Unreadable versions never count as newer. */
    fun isNewer(candidate: String, installed: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(installed) ?: return true
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** "v1.2.0" → "1.2", "v1.2.3" → "1.2.3": how versions are shown to people. */
    fun display(version: String): String {
        val parts = parse(version) ?: return version.removePrefix("v")
        val trimmed = if (parts.size == 3 && parts[2] == 0) parts.take(2) else parts
        return trimmed.joinToString(".")
    }
}
