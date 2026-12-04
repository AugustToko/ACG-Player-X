package top.geek_studio.chenlongcould.musicplayer.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SourceJsonDepthTest {
    @Test
    fun exactly64ContainerLevelsAreAccepted() {
        checkSourceJsonDepth("{\"data\":" + "[".repeat(63) + "0" + "]".repeat(63) + "}")
    }

    @Test
    fun excessiveDepthIsRejectedBeforeRecursiveParsing() {
        listOf(64, 10_000).forEach { arrays ->
            val failure = assertThrows(SourceException::class.java) {
                checkSourceJsonDepth("{\"data\":" + "[".repeat(arrays) + "0" + "]".repeat(arrays) + "}")
            }
            assertEquals(SourceErrorKind.PROTOCOL, failure.kind)
        }
    }

    @Test
    fun quotedBracketsAndEscapedQuotesDoNotCountAsContainers() {
        val brackets = "[{]}".repeat(10_000)
        checkSourceJsonDepth("{\"text\":\"$brackets\",\"escaped\":\"\\\"[\\\\]\\\"\",\"value\":[true,false,null,-1.5e+2]}")
    }

    @Test
    fun permissiveParserSyntaxCannotHideDeepContainers() {
        val deep = "[".repeat(100) + "0" + "]".repeat(100)
        listOf(
            "{\"value\":/* \" */$deep}",
            "{\"value\":// \"\n$deep}",
            "{\"value\":# \"\n$deep}",
            "{\"text\":'\"',\"value\":$deep}",
            "{key\":$deep}",
        ).forEach { json ->
            assertThrows(SourceException::class.java) { checkSourceJsonDepth(json) }
        }
    }

    @Test
    fun truncatedStringsAndMismatchedContainersFailSafely() {
        listOf("{\"a\":\"unterminated", "{\"a\":\"escaped\\", "{\"a\":[}", "]", "{\"a\":[").forEach { json ->
            assertThrows(SourceException::class.java) { checkSourceJsonDepth(json) }
        }
    }
}
