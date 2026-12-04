package top.geek_studio.chenlongcould.musicplayer.sources

/**
 * Iterative preflight before the platform's recursive JSONTokener. The byte limit alone does not
 * prevent stack exhaustion. Strings and escaped quotes do not contribute to container depth.
 * Reject nonstandard comments, single-quoted strings and quotes inside bare tokens: Android's
 * permissive parser otherwise could interpret a quote differently and bypass the depth count.
 */
internal fun checkSourceJsonDepth(text: String) {
    val closing = CharArray(MAX_SOURCE_JSON_DEPTH)
    var depth = 0
    var index = 0
    while (index < text.length) {
        when (val char = text[index]) {
            '"' -> {
                index++
                var closed = false
                while (index < text.length) {
                    val current = text[index++]
                    when {
                        current == '\\' -> {
                            if (index >= text.length) throw malformedJson()
                            index++
                        }
                        current == '"' -> {
                            closed = true
                            break
                        }
                        current.code < 32 -> throw malformedJson()
                    }
                }
                if (!closed) throw malformedJson()
            }
            '{', '[' -> {
                if (depth == MAX_SOURCE_JSON_DEPTH) {
                    throw SourceException(SourceErrorKind.PROTOCOL, "音乐源 JSON 嵌套超过 64 层上限")
                }
                closing[depth++] = if (char == '{') '}' else ']'
                index++
            }
            '}', ']' -> {
                if (depth == 0 || closing[--depth] != char) throw malformedJson()
                index++
            }
            ' ', '\t', '\r', '\n', ':', ',' -> index++
            else -> {
                val start = index
                while (index < text.length && !isJsonSeparator(text[index])) {
                    if (text[index] in "\"'/#\\") throw malformedJson()
                    index++
                }
                val token = text.substring(start, index)
                if (token != "true" && token != "false" && token != "null") {
                    // JSONTokener performs the final number/grammar validation. A bare token must
                    // not conceal quotes or comments that change where it begins parsing arrays.
                    if (token.isEmpty() || (token[0] != '-' && token[0] !in '0'..'9') ||
                        token.any { it !in '0'..'9' && it !in "-+.eE" }
                    ) throw malformedJson()
                }
            }
        }
    }
    if (depth != 0) throw malformedJson()
}

private const val MAX_SOURCE_JSON_DEPTH = 64

private fun isJsonSeparator(char: Char): Boolean = when (char) {
    '{', '}', '[', ']', ':', ',', ' ', '\t', '\r', '\n' -> true
    else -> false
}

private fun malformedJson() = SourceException(SourceErrorKind.PROTOCOL, "音乐源需要返回格式正确的标准 JSON")
