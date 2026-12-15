package com.infinitycode.terminal

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Incremental UTF-8 decoder for PTY reads.
 *
 * A raw [java.io.InputStream.read] can end in the middle of a multi-byte character. Decoding each
 * chunk independently (the old behaviour) produced replacement characters for emoji and non-Latin
 * text. This helper keeps the trailing partial sequence until the next read.
 */
class Utf8StreamDecoder {

    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    private var pending = ByteArray(0)

    @Synchronized
    fun decode(bytes: ByteArray, length: Int = bytes.size): String {
        if (length <= 0 && pending.isEmpty()) return ""
        val combined = if (pending.isEmpty()) {
            bytes.copyOf(length)
        } else {
            ByteArray(pending.size + length).also {
                System.arraycopy(pending, 0, it, 0, pending.size)
                System.arraycopy(bytes, 0, it, pending.size, length)
            }
        }
        val input = ByteBuffer.wrap(combined)
        val output = CharBuffer.allocate(combined.size * 2 + 4)
        decoder.decode(input, output, false)
        pending = ByteArray(input.remaining())
        if (pending.isNotEmpty()) input.get(pending)
        decoder.reset()
        output.flip()
        return output.toString()
    }

    @Synchronized
    fun reset() {
        pending = ByteArray(0)
        decoder.reset()
    }
}
