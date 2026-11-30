package space.iseki.executables.sbom

import kotlinx.serialization.Serializable
import space.iseki.purl.PUrl

/**
 * Represents a Go module with path, version and other information.
 *
 * @property path The module path
 * @property version The module version
 * @property sum The module checksum
 * @property replace The replacement module if this module is replaced
 */
@Serializable
data class GoModule internal constructor(
    val path: String,
    val version: String,
    val sum: String? = null,
    val replace: GoModule? = null,
) {
    val purl by lazy(LazyThreadSafetyMode.PUBLICATION) {
        PUrl.Builder().apply {
            type("golang")
            val chunks = path.split('/')
            if (chunks.size > 1) {
                namespace(chunks.subList(0, chunks.size - 1))
                name(chunks.last())
            } else {
                name(path)
            }
            version(version)
        }.build().toString()
    }
}

/**
 * Represents a Go build setting as key-value pair.
 *
 * @property key The setting key
 * @property value The setting value
 */
@Serializable
data class GoBuildSetting internal constructor(
    val key: String,
    val value: String,
)

/**
 * Represents Go build information extracted from a binary.
 *
 * @property goVersion Go toolchain version
 * @property path Main package path
 * @property main Main module
 * @property deps List of dependencies
 * @property settings Build settings
 */
@Serializable
data class GoBuildInfo internal constructor(
    val goVersion: String = "",
    val path: String = "",
    val main: GoModule? = null,
    val deps: List<GoModule> = emptyList(),
    val settings: List<GoBuildSetting> = emptyList(),
) {
    companion object {
        fun parse(data: String): GoBuildInfo {
            val lines = data.split('\n')
            var lineNum = 1

            var path = ""
            var main: GoModule? = null
            val deps = mutableListOf<GoModule>()
            val settings = mutableListOf<GoBuildSetting>()
            var last: GoModule? = null

            try {
                for (line in lines) {
                    when {
                        line.startsWith("path\t") -> {
                            path = line.removePrefix("path\t")
                        }

                        line.startsWith("mod\t") -> {
                            val elem = line.removePrefix("mod\t").split("\t")
                            main = parseModuleLine(elem)
                            last = main
                        }

                        line.startsWith("dep\t") -> {
                            val elem = line.removePrefix("dep\t").split("\t")
                            val dep = parseModuleLine(elem)
                            deps.add(dep)
                            last = dep
                        }

                        line.startsWith("=>\t") -> {
                            val elem = line.removePrefix("=>\t").split("\t")
                            if (elem.size != 3) {
                                error("expected 3 columns for replacement; got ${elem.size}")
                            }
                            if (last == null) {
                                error("replacement with no module on previous line")
                            }
                            val replacement = GoModule(
                                path = elem[0], version = elem[1], sum = elem[2]
                            )
                            val replaced = last.copy(replace = replacement)
                            if (main === last) main = replaced
                            if (deps.isNotEmpty() && deps.last() === last) {
                                deps[deps.lastIndex] = replaced
                            }
                            last = null
                        }

                        line.startsWith("build\t") -> {
                            settings.add(parseBuildSetting(line.removePrefix("build\t")))
                        }
                    }
                    lineNum++
                }
            } catch (e: Exception) {
                throw IllegalArgumentException("could not parse Go build info: line $lineNum: ${e.message}", e)
            }

            return GoBuildInfo(path = path, main = main, deps = deps, settings = settings)
        }

        private fun parseModuleLine(elem: List<String>): GoModule {
            if (elem.size != 2 && elem.size != 3) {
                error("expected 2 or 3 columns; got ${elem.size}")
            }
            val (path, version) = elem
            val sum = if (elem.size == 3) elem[2] else null
            return GoModule(path, version, sum)
        }

        private fun parseBuildSetting(kv: String): GoBuildSetting {
            if (kv.isEmpty()) error("build line missing '='")
            if (kv[0] == '=') error("build line with missing key")

            val key: String
            val rawValue: String
            if (kv[0] == '"' || kv[0] == '`') {
                val (quotedKey, end) = parseQuotedPrefix(kv, "key")
                if (end == kv.length) error("build line missing '=' after quoted key")
                if (kv[end] != '=') error("unexpected character after quoted key: ${kv[end]}")
                key = quotedKey
                rawValue = kv.substring(end + 1)
            } else {
                val equalIndex = kv.indexOf('=')
                if (equalIndex == -1) error("build line missing '=' after key")
                key = kv.substring(0, equalIndex)
                if (key.any { it in "= \t\r\n\"`" }) error("unquoted key must be quoted")
                rawValue = kv.substring(equalIndex + 1)
            }

            val value = if (rawValue.startsWith('"') || rawValue.startsWith('`')) {
                val (quotedValue, end) = parseQuotedPrefix(rawValue, "value")
                if (end != rawValue.length) error("invalid quoted value in build line")
                quotedValue
            } else {
                if (rawValue.any { it in " \t\r\n\"`" }) error("unquoted value must be quoted")
                rawValue
            }
            return GoBuildSetting(key, value)
        }

        // BuildInfo.String uses Go string literals, not JSON escapes. Byte escapes
        // must be assembled before UTF-8 decoding (for example, \xc3\xb6 is ö).
        // Malformed UTF-8 uses the same replacement policy as the binary reader.
        private fun parseQuotedPrefix(s: String, kind: String): Pair<String, Int> {
            fun invalid(): Nothing = error("invalid quoted $kind in build line")
            if (s[0] == '`') {
                val end = s.indexOf('`', 1)
                if (end == -1) invalid()
                return s.substring(1, end).replace("\r", "") to end + 1
            }

            val bytes = mutableListOf<Byte>()
            fun appendText(text: String) {
                bytes.addAll(text.encodeToByteArray().asList())
            }

            var pos = 1
            var textStart = pos
            while (pos < s.length) {
                when (s[pos]) {
                    '"' -> {
                        appendText(s.substring(textStart, pos))
                        return bytes.toByteArray().decodeToString() to pos + 1
                    }

                    '\n' -> invalid()
                    '\\' -> {
                        appendText(s.substring(textStart, pos))
                        pos++
                        if (pos == s.length) invalid()
                        when (val escape = s[pos++]) {
                            'a' -> bytes.add(7)
                            'b' -> bytes.add(8)
                            'f' -> bytes.add(12)
                            'n' -> bytes.add(10)
                            'r' -> bytes.add(13)
                            't' -> bytes.add(9)
                            'v' -> bytes.add(11)
                            '\\', '"' -> bytes.add(escape.code.toByte())
                            'x', 'u', 'U', in '0'..'7' -> {
                                val octal = escape in '0'..'7'
                                val digits = when (escape) {
                                    'x' -> 2
                                    'u' -> 4
                                    'U' -> 8
                                    else -> 3
                                }
                                if (octal) pos--
                                if (s.length - pos < digits) invalid()
                                var code = 0L
                                repeat(digits) {
                                    val digit = when (val c = s[pos++]) {
                                        in '0'..'9' -> c - '0'
                                        in 'a'..'f' -> c - 'a' + 10
                                        in 'A'..'F' -> c - 'A' + 10
                                        else -> invalid()
                                    }
                                    val radix = if (octal) 8 else 16
                                    if (digit >= radix) invalid()
                                    code = code * radix + digit
                                }
                                if (octal || escape == 'x') {
                                    if (code > 255) invalid()
                                    bytes.add(code.toByte())
                                } else {
                                    if (code > 0x10ffffL || code in 0xd800L..0xdfffL) invalid()
                                    val value = code.toInt()
                                    if (value < 0x10000) {
                                        appendText(value.toChar().toString())
                                    } else {
                                        appendText(
                                            charArrayOf(
                                                (0xd800 + ((value - 0x10000) shr 10)).toChar(),
                                                (0xdc00 + ((value - 0x10000) and 0x3ff)).toChar(),
                                            ).concatToString()
                                        )
                                    }
                                }
                            }

                            else -> invalid()
                        }
                        textStart = pos
                    }

                    else -> pos++
                }
            }
            invalid()
        }
    }
}
