package `fun`.abbas.replay.recorder.writer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class ReplayJsonTokenizerTest {
    @Test
    fun tokenizesObjectWithChineseAndEscapes() {
        val json = "{\"text\":\"你好\\\"\\n世界\",\"n\":-12.5,\"ok\":true,\"x\":null}"
        val tokens = tokenizeAll(json)
        assertEquals(JsonToken.BeginObject, tokens[0])
        assertEquals(JsonToken.StringValue("text"), tokens[1])
        assertEquals(JsonToken.Colon, tokens[2])
        assertEquals(JsonToken.StringValue("你好\"\n世界"), tokens[3])
        assertEquals(JsonToken.Comma, tokens[4])
        assertEquals(JsonToken.StringValue("n"), tokens[5])
        assertEquals(JsonToken.Colon, tokens[6])
        assertEquals(JsonToken.NumberValue("-12.5"), tokens[7])
        assertEquals(JsonToken.Comma, tokens[8])
        assertEquals(JsonToken.StringValue("ok"), tokens[9])
        assertEquals(JsonToken.Colon, tokens[10])
        assertEquals(JsonToken.BooleanValue(true), tokens[11])
        assertEquals(JsonToken.Comma, tokens[12])
        assertEquals(JsonToken.StringValue("x"), tokens[13])
        assertEquals(JsonToken.Colon, tokens[14])
        assertEquals(JsonToken.NullValue, tokens[15])
        assertEquals(JsonToken.EndObject, tokens[16])
        assertEquals(JsonToken.EndDocument, tokens[17])
    }

    @Test
    fun tokenizesUnicodeEscape() {
        val tokens = tokenizeAll("\"\\u4e2d\"")
        assertEquals(JsonToken.StringValue("中"), tokens[0])
    }

    @Test
    fun tokenizesLargeInteger() {
        val tokens = tokenizeAll("9223372036854775807")
        assertEquals(JsonToken.NumberValue("9223372036854775807"), tokens[0])
    }

    @Test
    fun rejectsTruncatedString() {
        try {
            tokenizeAll("\"abc")
            fail("expected JsonTokenException")
        } catch (error: JsonTokenException) {
            assertTrue(error.message!!.contains("Unterminated"))
        }
    }

    @Test
    fun rejectsTruncatedUtf8() {
        val bytes = byteArrayOf('"'.code.toByte(), 0xE4.toByte(), 0xB8.toByte(), '"'.code.toByte())
        try {
            tokenizeAll(bytes)
            fail("expected JsonTokenException")
        } catch (error: JsonTokenException) {
            assertTrue(error.message!!.contains("UTF-8"))
        }
    }

    @Test
    fun rejectsUnescapedControlCharacter() {
        val bytes = byteArrayOf('"'.code.toByte(), 0x01, '"'.code.toByte())
        try {
            tokenizeAll(bytes)
            fail("expected JsonTokenException")
        } catch (error: JsonTokenException) {
            assertTrue(error.message!!.contains("control"))
        }
    }

    @Test
    fun skipValueSkipsNestedStructures() {
        val tokenizer = ReplayJsonTokenizer(
            ByteArrayInputStream("""{"a":[1,{"b":true}],"c":2}""".toByteArray(Charsets.UTF_8)),
        )
        tokenizer.expect(JsonToken.BeginObject)
        assertEquals("a", tokenizer.expectString())
        tokenizer.expect(JsonToken.Colon)
        tokenizer.skipValue()
        tokenizer.expect(JsonToken.Comma)
        assertEquals("c", tokenizer.expectString())
        tokenizer.expect(JsonToken.Colon)
        assertEquals("2", tokenizer.expectNumberRaw())
        tokenizer.expect(JsonToken.EndObject)
    }

    @Test
    fun skipValueRejectsTrailingCommaInObject() {
        val tokenizer = ReplayJsonTokenizer(
            ByteArrayInputStream("""{"a":{"b":1,}}""".toByteArray(Charsets.UTF_8)),
        )
        tokenizer.expect(JsonToken.BeginObject)
        assertEquals("a", tokenizer.expectString())
        tokenizer.expect(JsonToken.Colon)
        try {
            tokenizer.skipValue()
            fail("expected JsonTokenException")
        } catch (error: JsonTokenException) {
            assertTrue(error.message!!.contains("Trailing comma"))
        }
    }

    @Test
    fun skipValueRejectsTrailingCommaInArray() {
        val tokenizer = ReplayJsonTokenizer(
            ByteArrayInputStream("""{"a":[1,]}""".toByteArray(Charsets.UTF_8)),
        )
        tokenizer.expect(JsonToken.BeginObject)
        assertEquals("a", tokenizer.expectString())
        tokenizer.expect(JsonToken.Colon)
        try {
            tokenizer.skipValue()
            fail("expected JsonTokenException")
        } catch (error: JsonTokenException) {
            assertTrue(error.message!!.contains("Trailing comma"))
        }
    }

    @Test
    fun skipValueAllowsEmptyObjectAndArray() {
        val tokenizer = ReplayJsonTokenizer(
            ByteArrayInputStream("""{"o":{},"a":[]}""".toByteArray(Charsets.UTF_8)),
        )
        tokenizer.expect(JsonToken.BeginObject)
        assertEquals("o", tokenizer.expectString())
        tokenizer.expect(JsonToken.Colon)
        tokenizer.skipValue()
        tokenizer.expect(JsonToken.Comma)
        assertEquals("a", tokenizer.expectString())
        tokenizer.expect(JsonToken.Colon)
        tokenizer.skipValue()
        tokenizer.expect(JsonToken.EndObject)
    }

    private fun tokenizeAll(json: String): List<JsonToken> =
        tokenizeAll(json.toByteArray(Charsets.UTF_8))

    private fun tokenizeAll(bytes: ByteArray): List<JsonToken> {
        val tokenizer = ReplayJsonTokenizer(ByteArrayInputStream(bytes))
        val tokens = ArrayList<JsonToken>()
        while (true) {
            val token = tokenizer.nextToken()
            tokens += token
            if (token is JsonToken.EndDocument) break
        }
        return tokens
    }
}
