package dev.kwuo.sftp.util

import java.util.Locale

/**
 * POSIX-safe single-quote shell escaping.
 * Required by AGENTS.md for every remote path passed into Chat or Term.
 */
object ShellQuote {
    fun quote(value: String): String {
        if (value.isEmpty()) return "''"
        // Wrap in single quotes and replace internal ' with '\''
        return "'" + value.replace("'", "'\\''") + "'"
    }

    fun joinQuoted(values: Iterable<String>): String =
        values.joinToString(" ") { quote(it) }
}

/**
 * POSIX path normalization and joining helpers.
 */
object PathUtils {
    fun join(base: String, child: String): String {
        if (child.startsWith("/")) return normalize(child)
        val trimmedBase = base.trimEnd('/')
        return if (trimmedBase.isEmpty()) "/$child" else normalize("$trimmedBase/$child")
    }

    fun parent(path: String): String {
        val norm = normalize(path)
        if (norm == "/" || norm == ".") return norm
        val idx = norm.lastIndexOf('/')
        return when {
            idx < 0 -> "."
            idx == 0 -> "/"
            else -> norm.substring(0, idx)
        }
    }

    fun name(path: String): String {
        val norm = normalize(path)
        if (norm == "/") return "/"
        val idx = norm.lastIndexOf('/')
        return if (idx < 0) norm else norm.substring(idx + 1)
    }

    fun normalize(path: String): String {
        val isAbs = path.startsWith("/")
        val parts = ArrayDeque<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    if (parts.isNotEmpty() && parts.last() != "..") {
                        parts.removeLast()
                    } else if (!isAbs) {
                        parts.addLast("..")
                    }
                }
                else -> parts.addLast(segment)
            }
        }
        val joined = parts.joinToString("/")
        return when {
            isAbs -> if (joined.isEmpty()) "/" else "/$joined"
            joined.isEmpty() -> "."
            else -> joined
        }
    }

    /**
     * Generates a non-colliding sibling name such as `report (1).pdf`.
     */
    fun uniqueSiblingName(original: String, existingNames: Set<String>): String {
        if (original !in existingNames) return original
        val dot = original.lastIndexOf('.')
        val hasExt = dot > 0 && dot < original.length - 1
        val stem = if (hasExt) original.substring(0, dot) else original
        val ext = if (hasExt) original.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = "$stem ($counter)$ext"
            if (candidate !in existingNames) return candidate
            counter++
        }
    }

    /**
     * Sanitizes a remote filename for local filesystem writes (no traversal).
     */
    fun sanitizeLocalFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace("\u0000", "")
            .trim()
        return if (base.isEmpty() || base == "." || base == "..") "unnamed" else base
    }
}

object HumanSize {
    fun format(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var unitIdx = 0
        while (value >= 1024.0 && unitIdx < units.lastIndex) {
            value /= 1024.0
            unitIdx++
        }
        return if (value >= 100.0) {
            String.format(Locale.US, "%.0f %s", value, units[unitIdx])
        } else {
            String.format(Locale.US, "%.1f %s", value, units[unitIdx])
        }
    }

    fun formatSpeed(bytesPerSec: Long): String =
        if (bytesPerSec <= 0L) "—" else "${format(bytesPerSec)}/s"

    fun formatEta(seconds: Long?): String {
        if (seconds == null || seconds < 0L) return ""
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }
}

object PosixMode {
    fun format(mode: Int, isDir: Boolean = false, isSymlink: Boolean = false): String {
        val perm = mode and 0x1FF // lowest 9 bits (rwxrwxrwx)
        val typeChar = when {
            isSymlink -> 'l'
            isDir -> 'd'
            else -> '-'
        }
        val chars = CharArray(10)
        chars[0] = typeChar
        chars[1] = if ((perm and 0b100_000_000) != 0) 'r' else '-'
        chars[2] = if ((perm and 0b010_000_000) != 0) 'w' else '-'
        chars[3] = if ((perm and 0b001_000_000) != 0) 'x' else '-'
        chars[4] = if ((perm and 0b000_100_000) != 0) 'r' else '-'
        chars[5] = if ((perm and 0b000_010_000) != 0) 'w' else '-'
        chars[6] = if ((perm and 0b000_001_000) != 0) 'x' else '-'
        chars[7] = if ((perm and 0b000_000_100) != 0) 'r' else '-'
        chars[8] = if ((perm and 0b000_000_010) != 0) 'w' else '-'
        chars[9] = if ((perm and 0b000_000_001) != 0) 'x' else '-'
        return String(chars)
    }

    fun toOctalString(mode: Int): String =
        (mode and 0xFFF).toString(8).padStart(3, '0')

    fun parseOctal(input: String): Int? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.length > 4) return null
        if (!trimmed.all { it in '0'..'7' }) return null
        return trimmed.toInt(8)
    }
}
