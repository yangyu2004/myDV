package com.github.mytv.dv.network.dto

import com.github.mytv.dv.network.ApiException
import java.io.Reader
import java.util.Locale

internal enum class JsonToken {
    BEGIN_OBJECT,
    END_OBJECT,
    BEGIN_ARRAY,
    END_ARRAY,
    STRING,
    NUMBER,
    BOOLEAN,
    NULL,
    EOF,
}

/**
 * Minimal strict RFC-8259 streaming JSON pull-parser with zero DOM allocation and
 * allocation-free [skipValue] for ignoring large unknown payload fields on low-RAM TVs.
 */
internal class StreamingJsonReader(
    private val reader: Reader,
    private val maxNestingDepth: Int = MAX_NESTING_DEPTH,
) {
    private val buffer = CharArray(BUFFER_SIZE)
    private var pos = 0
    private var limit = 0
    private var eof = false

    private val scratch = StringBuilder(64)
    private var skipStack: ByteArray? = null
    private var nestingDepth = 0

    // Tracks structural expectations for active open containers (for strict comma/colon checks).
    private val containerStates = ByteArray(maxNestingDepth)

    fun peek(): JsonToken {
        val c = peekNonWs()
        return when {
            c == -1 -> JsonToken.EOF
            c == '{'.code -> JsonToken.BEGIN_OBJECT
            c == '}'.code -> JsonToken.END_OBJECT
            c == '['.code -> JsonToken.BEGIN_ARRAY
            c == ']'.code -> JsonToken.END_ARRAY
            c == '"'.code -> JsonToken.STRING
            c == 't'.code || c == 'f'.code -> JsonToken.BOOLEAN
            c == 'n'.code -> JsonToken.NULL
            c == '-'.code || c in '0'.code..'9'.code -> JsonToken.NUMBER
            else -> throw invalid()
        }
    }

    fun beginObject() {
        expectChar('{')
        pushContainer(STATE_OBJ_START)
    }

    fun hasNextProperty(): Boolean {
        val state = currentContainerState()
        val c = peekNonWs()
        return when (state) {
            STATE_OBJ_START -> when (c) {
                '}'.code -> false
                '"'.code -> true
                else -> throw invalid()
            }
            STATE_OBJ_AFTER_VALUE -> when (c) {
                '}'.code -> false
                ','.code -> {
                    readChar() // consume ','
                    if (peekNonWs() != '"'.code) throw invalid()
                    setCurrentContainerState(STATE_OBJ_KEY_REQUIRED)
                    true
                }
                else -> throw invalid()
            }
            else -> throw invalid()
        }
    }

    fun nextName(): String {
        val state = currentContainerState()
        if (state != STATE_OBJ_START && state != STATE_OBJ_KEY_REQUIRED) throw invalid()
        val name = readStringInternal()
        expectChar(':')
        setCurrentContainerState(STATE_OBJ_AFTER_VALUE)
        return name
    }

    fun endObject() {
        val state = currentContainerState()
        if (state != STATE_OBJ_START && state != STATE_OBJ_AFTER_VALUE) throw invalid()
        expectChar('}')
        popContainer()
    }

    fun beginArray() {
        expectChar('[')
        pushContainer(STATE_ARR_START)
    }

    fun hasNextElement(): Boolean {
        val state = currentContainerState()
        val c = peekNonWs()
        return when (state) {
            STATE_ARR_START -> {
                if (c == ']'.code) {
                    false
                } else {
                    if (c == -1) throw invalid()
                    setCurrentContainerState(STATE_ARR_AFTER_VALUE)
                    true
                }
            }
            STATE_ARR_AFTER_VALUE -> when (c) {
                ']'.code -> false
                ','.code -> {
                    readChar() // consume ','
                    val next = peekNonWs()
                    if (next == ']'.code || next == -1) throw invalid()
                    true
                }
                else -> throw invalid()
            }
            else -> throw invalid()
        }
    }

    fun endArray() {
        val state = currentContainerState()
        if (state != STATE_ARR_START && state != STATE_ARR_AFTER_VALUE) throw invalid()
        expectChar(']')
        popContainer()
    }

    fun nextString(): String = readStringInternal()

    fun nextNumberRaw(): String {
        scratch.setLength(0)
        readNumber(scratch)
        return scratch.toString()
    }

    fun nextBoolean(): Boolean {
        val c = peekNonWs()
        return when (c) {
            't'.code -> {
                expectLiteral("true")
                true
            }
            'f'.code -> {
                expectLiteral("false")
                false
            }
            else -> throw invalid()
        }
    }

    fun nextNull() {
        expectLiteral("null")
    }

    fun expectEof() {
        if (nestingDepth != 0 || peekNonWs() != -1) throw invalid()
    }

    /**
     * Skips any RFC-8259 JSON value iteratively with zero heap allocation for strings/objects.
     */
    fun skipValue() {
        val stack = skipStack ?: ByteArray(maxNestingDepth).also { skipStack = it }
        var top = 0
        var expectingValue = true

        while (true) {
            if (expectingValue) {
                val c = peekNonWs()
                when {
                    c == '{'.code -> {
                        readChar()
                        if (nestingDepth + top >= maxNestingDepth) throw invalid()
                        stack[top++] = SKIP_OBJ_START
                    }
                    c == '['.code -> {
                        readChar()
                        if (nestingDepth + top >= maxNestingDepth) throw invalid()
                        stack[top++] = SKIP_ARR_START
                    }
                    c == '"'.code -> {
                        skipString()
                        expectingValue = false
                    }
                    c == 't'.code -> {
                        expectLiteral("true")
                        expectingValue = false
                    }
                    c == 'f'.code -> {
                        expectLiteral("false")
                        expectingValue = false
                    }
                    c == 'n'.code -> {
                        expectLiteral("null")
                        expectingValue = false
                    }
                    c == '-'.code || c in '0'.code..'9'.code -> {
                        readNumber(null)
                        expectingValue = false
                    }
                    else -> throw invalid()
                }
            }

            while (!expectingValue || (top > 0 && (stack[top - 1] == SKIP_OBJ_START || stack[top - 1] == SKIP_ARR_START))) {
                if (top == 0) return
                val c = peekNonWs()
                when (stack[top - 1]) {
                    SKIP_OBJ_START -> {
                        when (c) {
                            '}'.code -> {
                                readChar()
                                top--
                                expectingValue = false
                            }
                            '"'.code -> {
                                skipString()
                                expectChar(':')
                                stack[top - 1] = SKIP_OBJ_AFTER_VALUE
                                expectingValue = true
                            }
                            else -> throw invalid()
                        }
                    }
                    SKIP_OBJ_AFTER_VALUE -> {
                        when (c) {
                            '}'.code -> {
                                readChar()
                                top--
                                expectingValue = false
                            }
                            ','.code -> {
                                readChar()
                                if (peekNonWs() != '"'.code) throw invalid()
                                skipString()
                                expectChar(':')
                                expectingValue = true
                            }
                            else -> throw invalid()
                        }
                    }
                    SKIP_ARR_START -> {
                        when (c) {
                            ']'.code -> {
                                readChar()
                                top--
                                expectingValue = false
                            }
                            -1 -> throw invalid()
                            else -> {
                                stack[top - 1] = SKIP_ARR_AFTER_VALUE
                                expectingValue = true
                            }
                        }
                    }
                    SKIP_ARR_AFTER_VALUE -> {
                        when (c) {
                            ']'.code -> {
                                readChar()
                                top--
                                expectingValue = false
                            }
                            ','.code -> {
                                readChar()
                                val next = peekNonWs()
                                if (next == ']'.code || next == -1) throw invalid()
                                expectingValue = true
                            }
                            else -> throw invalid()
                        }
                    }
                }
                if (expectingValue) break
            }
        }
    }

    /** Matches `data["status_code"]?.jsonPrimitive?.intOrNull` semantics strictly. */
    fun readStrictStatusCode(): Int? = when (peek()) {
        JsonToken.NUMBER -> nextNumberRaw().toIntOrNull()
        JsonToken.STRING -> nextString().toIntOrNull()
        JsonToken.NULL -> {
            nextNull()
            null
        }
        JsonToken.BOOLEAN, JsonToken.BEGIN_OBJECT, JsonToken.BEGIN_ARRAY -> {
            skipValue()
            null
        }
        JsonToken.END_OBJECT, JsonToken.END_ARRAY, JsonToken.EOF -> throw invalid()
    }

    fun readFlexibleString(): String = when (peek()) {
        JsonToken.STRING -> nextString()
        JsonToken.NUMBER -> nextNumberRaw()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        JsonToken.NULL -> {
            nextNull()
            ""
        }
        JsonToken.BEGIN_OBJECT, JsonToken.BEGIN_ARRAY -> {
            skipValue()
            ""
        }
        JsonToken.END_OBJECT, JsonToken.END_ARRAY, JsonToken.EOF -> throw invalid()
    }

    fun readFlexibleLong(): Long = when (peek()) {
        JsonToken.NUMBER -> {
            val text = nextNumberRaw()
            text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong() ?: 0L
        }
        JsonToken.STRING -> {
            val text = nextString().trim()
            text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong() ?: 0L
        }
        JsonToken.NULL -> {
            nextNull()
            0L
        }
        JsonToken.BOOLEAN, JsonToken.BEGIN_OBJECT, JsonToken.BEGIN_ARRAY -> {
            skipValue()
            0L
        }
        JsonToken.END_OBJECT, JsonToken.END_ARRAY, JsonToken.EOF -> throw invalid()
    }

    fun readFlexibleInt(): Int = when (peek()) {
        JsonToken.NUMBER -> parseFlexibleInt(nextNumberRaw())
        JsonToken.STRING -> parseFlexibleInt(nextString().trim())
        JsonToken.NULL -> {
            nextNull()
            0
        }
        JsonToken.BOOLEAN, JsonToken.BEGIN_OBJECT, JsonToken.BEGIN_ARRAY -> {
            skipValue()
            0
        }
        JsonToken.END_OBJECT, JsonToken.END_ARRAY, JsonToken.EOF -> throw invalid()
    }

    fun readFlexibleBoolean(): Boolean = when (peek()) {
        JsonToken.BOOLEAN -> nextBoolean()
        JsonToken.NUMBER -> nextNumberRaw().toLongOrNull()?.let { it != 0L } ?: false
        JsonToken.STRING -> parseBooleanString(nextString(), positiveOnly = false)
        JsonToken.NULL -> {
            nextNull()
            false
        }
        JsonToken.BEGIN_OBJECT, JsonToken.BEGIN_ARRAY -> {
            skipValue()
            false
        }
        JsonToken.END_OBJECT, JsonToken.END_ARRAY, JsonToken.EOF -> throw invalid()
    }

    fun readPositiveFlag(): Boolean = when (peek()) {
        JsonToken.BOOLEAN -> nextBoolean()
        JsonToken.NUMBER -> nextNumberRaw().toLongOrNull()?.let { it > 0L } ?: false
        JsonToken.STRING -> parseBooleanString(nextString(), positiveOnly = true)
        JsonToken.NULL -> {
            nextNull()
            false
        }
        JsonToken.BEGIN_OBJECT, JsonToken.BEGIN_ARRAY -> {
            skipValue()
            false
        }
        JsonToken.END_OBJECT, JsonToken.END_ARRAY, JsonToken.EOF -> throw invalid()
    }

    private fun parseFlexibleInt(text: String): Int =
        text.toIntOrNull()
            ?: text.toLongOrNull()?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
            ?: text.toDoubleOrNull()?.toInt()
            ?: 0

    private fun parseBooleanString(raw: String, positiveOnly: Boolean): Boolean {
        val trimmed = raw.trim()
        return when (trimmed.lowercase(Locale.US)) {
            "true", "1" -> true
            "false", "0", "" -> false
            else -> trimmed.toLongOrNull()?.let { if (positiveOnly) it > 0L else it != 0L } ?: false
        }
    }

    private fun readStringInternal(): String {
        expectChar('"')
        scratch.setLength(0)
        while (true) {
            val c = readChar()
            when {
                c == -1 -> throw invalid()
                c == '"'.code -> return scratch.toString()
                c == '\\'.code -> scratch.append(readEscapeChar())
                c < 0x20 -> throw invalid()
                else -> scratch.append(c.toChar())
            }
        }
    }

    private fun skipString() {
        expectChar('"')
        while (true) {
            val c = readChar()
            when {
                c == -1 -> throw invalid()
                c == '"'.code -> return
                c == '\\'.code -> readEscapeChar()
                c < 0x20 -> throw invalid()
            }
        }
    }

    private fun readEscapeChar(): Char {
        val esc = readChar()
        return when (esc) {
            '"'.code -> '"'
            '\\'.code -> '\\'
            '/'.code -> '/'
            'b'.code -> '\b'
            'f'.code -> '\u000C'
            'n'.code -> '\n'
            'r'.code -> '\r'
            't'.code -> '\t'
            'u'.code -> {
                var code = 0
                repeat(4) {
                    val h = readChar()
                    val digit = when (h) {
                        in '0'.code..'9'.code -> h - '0'.code
                        in 'a'.code..'f'.code -> h - 'a'.code + 10
                        in 'A'.code..'F'.code -> h - 'A'.code + 10
                        else -> throw invalid()
                    }
                    code = (code shl 4) or digit
                }
                code.toChar()
            }
            else -> throw invalid()
        }
    }

    private fun readNumber(out: StringBuilder?) {
        var c = peekChar()
        if (c == '-'.code) {
            out?.append('-')
            readChar()
            c = peekChar()
        }
        if (c == '0'.code) {
            out?.append('0')
            readChar()
        } else if (c in '1'.code..'9'.code) {
            while (true) {
                val d = peekChar()
                if (d in '0'.code..'9'.code) {
                    out?.append(d.toChar())
                    readChar()
                } else {
                    break
                }
            }
        } else {
            throw invalid()
        }

        if (peekChar() == '.'.code) {
            out?.append('.')
            readChar()
            if (peekChar() !in '0'.code..'9'.code) throw invalid()
            while (true) {
                val d = peekChar()
                if (d in '0'.code..'9'.code) {
                    out?.append(d.toChar())
                    readChar()
                } else {
                    break
                }
            }
        }

        val exp = peekChar()
        if (exp == 'e'.code || exp == 'E'.code) {
            out?.append(exp.toChar())
            readChar()
            val sign = peekChar()
            if (sign == '+'.code || sign == '-'.code) {
                out?.append(sign.toChar())
                readChar()
            }
            if (peekChar() !in '0'.code..'9'.code) throw invalid()
            while (true) {
                val d = peekChar()
                if (d in '0'.code..'9'.code) {
                    out?.append(d.toChar())
                    readChar()
                } else {
                    break
                }
            }
        }
    }

    private fun expectLiteral(literal: String) {
        peekNonWs()
        for (ch in literal) {
            if (readChar() != ch.code) throw invalid()
        }
    }

    private fun expectChar(expected: Char) {
        val c = peekNonWs()
        if (c != expected.code) throw invalid()
        readChar()
    }

    private fun peekNonWs(): Int {
        while (true) {
            val c = peekChar()
            if (c == ' '.code || c == '\t'.code || c == '\n'.code || c == '\r'.code) {
                readChar()
            } else {
                return c
            }
        }
    }

    private fun peekChar(): Int {
        if (pos < limit) return buffer[pos].code
        if (eof) return -1
        refill()
        return if (pos < limit) buffer[pos].code else -1
    }

    private fun readChar(): Int {
        if (pos < limit) return buffer[pos++].code
        if (eof) return -1
        refill()
        return if (pos < limit) buffer[pos++].code else -1
    }

    private fun refill() {
        val count = reader.read(buffer, 0, buffer.size)
        if (count == -1) {
            eof = true
            pos = 0
            limit = 0
        } else {
            pos = 0
            limit = count
        }
    }

    private fun pushContainer(state: Byte) {
        if (nestingDepth >= maxNestingDepth) throw invalid()
        containerStates[nestingDepth++] = state
    }

    private fun popContainer() {
        if (nestingDepth <= 0) throw invalid()
        nestingDepth--
    }

    private fun currentContainerState(): Byte {
        if (nestingDepth <= 0) throw invalid()
        return containerStates[nestingDepth - 1]
    }

    private fun setCurrentContainerState(state: Byte) {
        containerStates[nestingDepth - 1] = state
    }

    private fun invalid(): ApiException.InvalidResponse = ApiException.InvalidResponse()

    private companion object {
        const val BUFFER_SIZE = 8192
        const val MAX_NESTING_DEPTH = 128

        const val STATE_OBJ_START: Byte = 1
        const val STATE_OBJ_KEY_REQUIRED: Byte = 2
        const val STATE_OBJ_AFTER_VALUE: Byte = 3
        const val STATE_ARR_START: Byte = 4
        const val STATE_ARR_AFTER_VALUE: Byte = 5

        const val SKIP_OBJ_START: Byte = 1
        const val SKIP_OBJ_AFTER_VALUE: Byte = 2
        const val SKIP_ARR_START: Byte = 3
        const val SKIP_ARR_AFTER_VALUE: Byte = 4
    }
}
