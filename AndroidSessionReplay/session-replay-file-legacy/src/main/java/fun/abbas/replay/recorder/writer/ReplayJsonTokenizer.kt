package `fun`.abbas.replay.recorder.writer

import java.io.IOException
import java.io.InputStream

/**
 * Streaming JSON tokenizer. Produces one token at a time without retaining the full input.
 * UTF-8 decoding is strict (malformed sequences fail immediately).
 */
internal class ReplayJsonTokenizer(
    private val input: InputStream,
) {
    private var peeked: Int = -2 // -2 = unread, -1 = EOF
    private var finished = false

    fun nextToken(): JsonToken {
        if (finished) return JsonToken.EndDocument
        skipWhitespace()
        val c = peek()
        if (c < 0) {
            finished = true
            return JsonToken.EndDocument
        }
        return when (c) {
            '{'.code -> {
                read()
                JsonToken.BeginObject
            }
            '}'.code -> {
                read()
                JsonToken.EndObject
            }
            '['.code -> {
                read()
                JsonToken.BeginArray
            }
            ']'.code -> {
                read()
                JsonToken.EndArray
            }
            ':'.code -> {
                read()
                JsonToken.Colon
            }
            ','.code -> {
                read()
                JsonToken.Comma
            }
            '"'.code -> JsonToken.StringValue(readString())
            '-'.code, in '0'.code..'9'.code -> JsonToken.NumberValue(readNumber())
            't'.code -> {
                expectLiteral("true")
                JsonToken.BooleanValue(true)
            }
            'f'.code -> {
                expectLiteral("false")
                JsonToken.BooleanValue(false)
            }
            'n'.code -> {
                expectLiteral("null")
                JsonToken.NullValue
            }
            else -> throw JsonTokenException(
                "Unexpected character U+${c.toString(16).uppercase()} in JSON",
            )
        }
    }

    /**
     * After a name token context, callers typically consume [Colon] then this helper
     * when the following value must be skipped entirely.
     */
    fun skipValue() {
        when (val token = nextToken()) {
            JsonToken.BeginObject -> skipObject()
            JsonToken.BeginArray -> skipArray()
            is JsonToken.StringValue,
            is JsonToken.NumberValue,
            is JsonToken.BooleanValue,
            JsonToken.NullValue,
            -> Unit
            else -> throw JsonTokenException("Expected JSON value, got $token")
        }
    }

    private fun skipObject() {
        var expectMember = true
        var empty = true
        while (true) {
            when (val token = nextToken()) {
                JsonToken.EndObject -> {
                    if (expectMember && !empty) {
                        throw JsonTokenException("Trailing comma in object")
                    }
                    return
                }
                JsonToken.Comma -> {
                    if (expectMember) throw JsonTokenException("Unexpected comma in object")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) throw JsonTokenException("Expected comma or end of object")
                    expect(JsonToken.Colon)
                    skipValue()
                    empty = false
                    expectMember = false
                }
                else -> throw JsonTokenException("Expected object member name, got $token")
            }
        }
    }

    private fun skipArray() {
        var expectValue = true
        var empty = true
        while (true) {
            when (val token = nextToken()) {
                JsonToken.EndArray -> {
                    if (expectValue && !empty) {
                        throw JsonTokenException("Trailing comma in array")
                    }
                    return
                }
                JsonToken.Comma -> {
                    if (expectValue) throw JsonTokenException("Unexpected comma in array")
                    expectValue = true
                }
                else -> {
                    if (!expectValue) throw JsonTokenException("Expected comma or end of array")
                    skipFromToken(token)
                    empty = false
                    expectValue = false
                }
            }
        }
    }

    private fun skipFromToken(token: JsonToken) {
        when (token) {
            JsonToken.BeginObject -> skipObject()
            JsonToken.BeginArray -> skipArray()
            is JsonToken.StringValue,
            is JsonToken.NumberValue,
            is JsonToken.BooleanValue,
            JsonToken.NullValue,
            -> Unit
            else -> throw JsonTokenException("Expected JSON value, got $token")
        }
    }

    fun expect(expected: JsonToken) {
        val actual = nextToken()
        if (actual != expected) {
            throw JsonTokenException("Expected $expected, got $actual")
        }
    }

    fun expectString(): String {
        val token = nextToken()
        if (token !is JsonToken.StringValue) {
            throw JsonTokenException("Expected string, got $token")
        }
        return token.value
    }

    fun expectNumberRaw(): String {
        val token = nextToken()
        if (token !is JsonToken.NumberValue) {
            throw JsonTokenException("Expected number, got $token")
        }
        return token.raw
    }

    private fun readString(): String {
        // Leading '"'
        if (read() != '"'.code) throw JsonTokenException("Expected '\"'")
        val out = StringBuilder()
        while (true) {
            val c = read()
            if (c < 0) throw JsonTokenException("Unterminated string")
            when (c) {
                '"'.code -> return out.toString()
                '\\'.code -> out.appendCodePoint(readEscape())
                in 0..0x1F -> throw JsonTokenException(
                    "Unescaped control character U+${c.toString(16).uppercase()} in string",
                )
                else -> out.appendCodePoint(c)
            }
        }
    }

    private fun readEscape(): Int {
        val c = read()
        if (c < 0) throw JsonTokenException("Unterminated escape in string")
        return when (c) {
            '"'.code, '\\'.code, '/'.code -> c
            'b'.code -> '\b'.code
            'f'.code -> '\u000C'.code
            'n'.code -> '\n'.code
            'r'.code -> '\r'.code
            't'.code -> '\t'.code
            'u'.code -> {
                var value = 0
                repeat(4) {
                    val h = read()
                    if (h < 0) throw JsonTokenException("Unterminated unicode escape")
                    val digit = hexValue(h)
                        ?: throw JsonTokenException("Invalid unicode escape")
                    value = (value shl 4) or digit
                }
                value
            }
            else -> throw JsonTokenException(
                "Invalid escape \\${c.toChar()}",
            )
        }
    }

    private fun hexValue(c: Int): Int? = when (c) {
        in '0'.code..'9'.code -> c - '0'.code
        in 'a'.code..'f'.code -> c - 'a'.code + 10
        in 'A'.code..'F'.code -> c - 'A'.code + 10
        else -> null
    }

    private fun readNumber(): String {
        val out = StringBuilder()
        var c = peek()
        if (c == '-'.code) {
            out.append('-')
            read()
            c = peek()
        }
        if (c < 0) throw JsonTokenException("Invalid number")
        if (c == '0'.code) {
            out.append('0')
            read()
            c = peek()
            if (c in '0'.code..'9'.code) {
                throw JsonTokenException("Leading zeros are not allowed in JSON numbers")
            }
        } else if (c in '1'.code..'9'.code) {
            while (c in '0'.code..'9'.code) {
                out.append(c.toChar())
                read()
                c = peek()
            }
        } else {
            throw JsonTokenException("Invalid number")
        }
        if (c == '.'.code) {
            out.append('.')
            read()
            c = peek()
            if (c !in '0'.code..'9'.code) throw JsonTokenException("Invalid fractional number")
            while (c in '0'.code..'9'.code) {
                out.append(c.toChar())
                read()
                c = peek()
            }
        }
        if (c == 'e'.code || c == 'E'.code) {
            out.append(c.toChar())
            read()
            c = peek()
            if (c == '+'.code || c == '-'.code) {
                out.append(c.toChar())
                read()
                c = peek()
            }
            if (c !in '0'.code..'9'.code) throw JsonTokenException("Invalid exponent")
            while (c in '0'.code..'9'.code) {
                out.append(c.toChar())
                read()
                c = peek()
            }
        }
        return out.toString()
    }

    private fun expectLiteral(literal: String) {
        for (ch in literal) {
            val c = read()
            if (c != ch.code) {
                throw JsonTokenException("Expected '$literal'")
            }
        }
        val next = peek()
        if (next >= 0 && isLiteralContinue(next)) {
            throw JsonTokenException("Expected '$literal'")
        }
    }

    private fun isLiteralContinue(c: Int): Boolean =
        c in 'a'.code..'z'.code ||
            c in 'A'.code..'Z'.code ||
            c in '0'.code..'9'.code ||
            c == '_'.code

    private fun skipWhitespace() {
        while (true) {
            val c = peek()
            if (c < 0) return
            if (c == ' '.code || c == '\t'.code || c == '\n'.code || c == '\r'.code) {
                read()
            } else {
                return
            }
        }
    }

    private fun peek(): Int {
        if (peeked == -2) {
            peeked = readUtf8CodePoint()
        }
        return peeked
    }

    private fun read(): Int {
        val c = peek()
        peeked = -2
        return c
    }

    /**
     * Reads one Unicode code point from UTF-8. Rejects overlong encodings, surrogates,
     * and truncated sequences.
     */
    private fun readUtf8CodePoint(): Int {
        val b0 = try {
            input.read()
        } catch (error: IOException) {
            throw JsonTokenException("I/O error while reading JSON", error)
        }
        if (b0 < 0) return -1
        return when {
            b0 < 0x80 -> b0
            b0 and 0xE0 == 0xC0 -> {
                val b1 = readContinuation()
                val cp = ((b0 and 0x1F) shl 6) or (b1 and 0x3F)
                if (cp < 0x80) throw JsonTokenException("Overlong UTF-8 encoding")
                cp
            }
            b0 and 0xF0 == 0xE0 -> {
                val b1 = readContinuation()
                val b2 = readContinuation()
                val cp = ((b0 and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F)
                if (cp < 0x800) throw JsonTokenException("Overlong UTF-8 encoding")
                if (cp in 0xD800..0xDFFF) throw JsonTokenException("UTF-8 surrogate code point")
                cp
            }
            b0 and 0xF8 == 0xF0 -> {
                val b1 = readContinuation()
                val b2 = readContinuation()
                val b3 = readContinuation()
                val cp = ((b0 and 0x07) shl 18) or
                    ((b1 and 0x3F) shl 12) or
                    ((b2 and 0x3F) shl 6) or
                    (b3 and 0x3F)
                if (cp < 0x10000) throw JsonTokenException("Overlong UTF-8 encoding")
                if (cp > 0x10FFFF) throw JsonTokenException("Invalid UTF-8 code point")
                cp
            }
            else -> throw JsonTokenException(
                "Invalid UTF-8 lead byte 0x${b0.toString(16).uppercase()}",
            )
        }
    }

    private fun readContinuation(): Int {
        val b = try {
            input.read()
        } catch (error: IOException) {
            throw JsonTokenException("I/O error while reading JSON", error)
        }
        if (b < 0) throw JsonTokenException("Truncated UTF-8 sequence")
        if (b and 0xC0 != 0x80) {
            throw JsonTokenException("Invalid UTF-8 continuation byte 0x${b.toString(16).uppercase()}")
        }
        return b
    }
}

internal sealed interface JsonToken {
    data object BeginObject : JsonToken
    data object EndObject : JsonToken
    data object BeginArray : JsonToken
    data object EndArray : JsonToken
    data object Colon : JsonToken
    data object Comma : JsonToken
    data class StringValue(val value: String) : JsonToken
    data class NumberValue(val raw: String) : JsonToken
    data class BooleanValue(val value: Boolean) : JsonToken
    data object NullValue : JsonToken
    data object EndDocument : JsonToken
}

internal class JsonTokenException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
