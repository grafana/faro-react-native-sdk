package com.grafana.faro.reactnative

import com.google.protobuf.CodedInputStream
import com.google.protobuf.WireFormat
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Parses Android tombstone protobuf without generated [TombstoneProtos.Tombstone.parseFrom].
 *
 * Release builds (R8) can strip protobuf generated fields, breaking parseFrom even when the wire
 * bytes are valid. This parser is R8-safe.
 *
 * Only the fields the backtrace needs are decoded. Other threads, log buffers, open files and
 * unknown fields are skipped. A truncated or malformed tombstone still returns what was read
 * before the bad field, as long as that includes a backtrace.
 */
internal object TombstoneWireParser {

    /**
     * Upper bound on bytes read or skipped from a stream. Real tombstones are a few MiB; the cap
     * keeps a corrupt or runaway stream from costing unbounded time and memory at startup.
     */
    private const val MAX_STREAM_BYTES = 16 * 1024 * 1024

    /**
     * Largest single field copied into memory (signal, a thread, a mapping). The crashing thread is
     * tens of KiB; a larger field is corrupt or not needed and is skipped instead.
     */
    private const val MAX_FIELD_BYTES = 1024 * 1024

    /** Memory mappings kept to name libraries; real apps have a few thousand. */
    private const val MAX_MEMORY_MAPPINGS = 20_000

    private val architectureLabels = mapOf(
        0 to "arm",
        1 to "arm64",
        2 to "x86",
        3 to "x86_64",
        4 to "riscv64",
        5 to "unknown",
    )

    /**
     * Parses a tombstone held in memory. Set [truncated] when [bytes] is only the start of a longer
     * tombstone: a parse that ends cleanly at a field boundary is then still treated as cut off.
     */
    fun parse(bytes: ByteArray, truncated: Boolean = false): ParsedTombstoneData? {
        if (bytes.isEmpty()) {
            return null
        }

        parseMessage(CodedInputStream.newInstance(bytes), truncated)?.let { return it }

        // Some Android builds wrap the tombstone in an outer message; scan nested payloads.
        for (nested in extractLengthDelimitedMessages(bytes)) {
            parseMessage(CodedInputStream.newInstance(nested))?.let { return it }
        }

        return null
    }

    /**
     * Parses a tombstone field by field from [input] without buffering the whole stream, so the
     * tombstone size does not matter. The caller owns and closes [input].
     */
    fun parse(input: InputStream): ParsedTombstoneData? {
        return parseMessage(CodedInputStream.newInstance(ByteLimitedInputStream(input, MAX_STREAM_BYTES.toLong())))
    }

    /**
     * Reads a length-delimited field into memory, or skips it and returns null when it is larger
     * than [MAX_FIELD_BYTES], so a corrupt length never turns into a large allocation.
     */
    private fun readBoundedBytes(input: CodedInputStream): ByteArray? {
        val length = input.readRawVarint32()
        if (length < 0 || length > MAX_FIELD_BYTES) {
            input.skipRawBytes(length)
            return null
        }
        return input.readRawBytes(length)
    }

    /**
     * Fails once more than [limit] bytes were read or skipped. CodedInputStream's own size limit
     * does not count fields it skips through [InputStream.skip].
     */
    private class ByteLimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var consumed = 0L

        private fun count(bytes: Long) {
            consumed += bytes
            if (consumed > limit) {
                throw IOException("Tombstone stream exceeded $limit bytes")
            }
        }

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) {
                count(1)
            }
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val read = super.read(buffer, offset, length)
            if (read > 0) {
                count(read.toLong())
            }
            return read
        }

        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0) {
                count(skipped)
            }
            return skipped
        }

        override fun markSupported(): Boolean = false
    }

    private class TombstoneFields {
        var arch = "unknown"
        var pid = 0
        var tid = 0
        var signalName = ""
        var signalNumber = 0
        var abortMessage = ""

        /** Threads skipped for being over [MAX_FIELD_BYTES]; `tid` may only arrive after them. */
        val oversizedThreadIds = mutableSetOf<Int>()
        val threads = linkedMapOf<Int, ParsedThreadData>()
        val memoryMappings = mutableListOf<ParsedMemoryMapping>()
    }

    /** Returns null unless a thread with a backtrace was read. */
    private fun parseMessage(input: CodedInputStream, truncated: Boolean = false): ParsedTombstoneData? {
        val fields = TombstoneFields()
        var complete = false
        try {
            readTombstoneFields(input, fields)
            complete = !truncated
        } catch (_: IOException) {
            // Truncated or malformed. Keep the fields read before this point.
        } catch (_: IndexOutOfBoundsException) {
            // Same as above, for malformed nested lengths.
        }

        if (fields.threads.values.none { it.backtrace.isNotEmpty() }) {
            return null
        }
        // Another thread is only a fallback when the tombstone has no crashing thread at all. If the
        // crashing thread was skipped, or it or `tid` may sit after a truncation, the fallback would
        // be reported as the crash; return null so the caller uses the cached trace or the exit
        // status instead.
        val crashThreadMissing = fields.tid == 0 || fields.threads[fields.tid] == null
        if (crashThreadMissing && (fields.tid in fields.oversizedThreadIds || !complete)) {
            return null
        }

        return ParsedTombstoneData(
            arch = fields.arch,
            pid = fields.pid,
            tid = fields.tid,
            signalName = fields.signalName,
            signalNumber = fields.signalNumber,
            abortMessage = fields.abortMessage,
            threads = fields.threads,
            memoryMappings = fields.memoryMappings,
        )
    }

    private fun readTombstoneFields(input: CodedInputStream, fields: TombstoneFields) {
        while (true) {
            val tag = input.readTag()
            if (tag == 0) {
                return
            }

            when (WireFormat.getTagFieldNumber(tag)) {
                1 -> fields.arch = architectureLabels[input.readEnum()] ?: "unknown"
                5 -> fields.pid = input.readUInt32()
                6 -> fields.tid = input.readUInt32()
                10 -> readBoundedBytes(input)?.let(::parseSignal)?.let { signal ->
                    fields.signalName = signal.first
                    fields.signalNumber = signal.second
                }
                // Bounded like the other fields. Decoded leniently: it is display text and comes before
                // the threads, so invalid UTF-8 must not end the parse and lose the crash.
                14 -> readBoundedBytes(input)?.let { fields.abortMessage = String(it, Charsets.UTF_8) }
                16 -> readThreadMapEntry(input, fields)
                17 -> if (fields.memoryMappings.size < MAX_MEMORY_MAPPINGS) {
                    readBoundedBytes(input)?.let { fields.memoryMappings.add(parseMemoryMapping(it)) }
                } else {
                    input.skipField(tag)
                }
                else -> input.skipField(tag)
            }
        }
    }

    /**
     * Reads one `threads` map entry in place. When the crashing thread id is already known (`tid`
     * precedes `threads` on the wire), other threads are skipped without being decoded, except
     * while [keepOtherThread] is set: the first thread with a backtrace is kept as the formatter's
     * fallback for a tombstone without an entry for the crashing thread.
     */
    private fun readThreadMapEntry(input: CodedInputStream, fields: TombstoneFields) {
        val crashTid = fields.tid
        val keepOtherThread = fields.threads.values.none { it.backtrace.isNotEmpty() }
        val length = input.readRawVarint32()
        // An entry cannot be larger than the stream cap. Rejecting it also keeps the limit below
        // Int.MAX_VALUE, which `bytesUntilLimit` reports as "no limit".
        if (length < 0 || length > MAX_STREAM_BYTES) {
            throw IOException("Tombstone threads entry length $length is out of range")
        }
        val previousLimit = input.pushLimit(length)
        var threadId = 0
        var thread: ParsedThreadData? = null
        while (true) {
            val tag = input.readTag()
            if (tag == 0) {
                break
            }
            when (WireFormat.getTagFieldNumber(tag)) {
                1 -> threadId = input.readUInt32()
                2 -> if (!keepOtherThread && crashTid != 0 && threadId != 0 && threadId != crashTid) {
                    input.skipField(tag)
                } else {
                    val bytes = readBoundedBytes(input)
                    if (bytes == null && threadId != 0) {
                        fields.oversizedThreadIds.add(threadId)
                    }
                    thread = bytes?.let(::parseThread)
                }
                else -> input.skipField(tag)
            }
        }
        // `readTag()` also returns 0 when the stream ends inside the entry. Treat that as a cut-off,
        // so an entry with only its key does not leave the parse looking complete.
        if (input.bytesUntilLimit > 0) {
            throw IOException("Tombstone ended inside a threads entry")
        }
        input.popLimit(previousLimit)
        thread?.let { fields.threads[threadId] = it }
    }

    private fun parseSignal(bytes: ByteArray): Pair<String, Int>? {
        val input = CodedInputStream.newInstance(bytes)
        var number = 0
        var name = ""
        while (true) {
            val tag = input.readTag()
            if (tag == 0) {
                break
            }
            when (WireFormat.getTagFieldNumber(tag)) {
                1 -> number = input.readInt32()
                2 -> name = input.readStringRequireUtf8()
                else -> input.skipField(tag)
            }
        }
        return name to number
    }

    private fun parseThread(bytes: ByteArray): ParsedThreadData {
        val input = CodedInputStream.newInstance(bytes)
        var id = 0
        var name = ""
        val backtrace = mutableListOf<ParsedBacktraceFrame>()
        while (true) {
            val tag = input.readTag()
            if (tag == 0) {
                break
            }
            when (WireFormat.getTagFieldNumber(tag)) {
                1 -> id = input.readInt32()
                2 -> name = input.readStringRequireUtf8()
                4 -> backtrace.add(parseBacktraceFrame(input.readBytes().toByteArray()))
                else -> input.skipField(tag)
            }
        }
        return ParsedThreadData(id = id, name = name, backtrace = backtrace)
    }

    private fun parseBacktraceFrame(bytes: ByteArray): ParsedBacktraceFrame {
        val input = CodedInputStream.newInstance(bytes)
        var relPc = 0L
        var pc = 0L
        var functionName = ""
        var functionOffset = 0L
        var fileName = ""
        var buildId = ""
        while (true) {
            val tag = input.readTag()
            if (tag == 0) {
                break
            }
            when (WireFormat.getTagFieldNumber(tag)) {
                1 -> relPc = input.readUInt64()
                2 -> pc = input.readUInt64()
                4 -> functionName = input.readStringRequireUtf8()
                5 -> functionOffset = input.readUInt64()
                6 -> fileName = input.readStringRequireUtf8()
                8 -> buildId = input.readStringRequireUtf8()
                else -> input.skipField(tag)
            }
        }
        return ParsedBacktraceFrame(
            relPc = relPc,
            pc = pc,
            functionName = functionName,
            functionOffset = functionOffset,
            fileName = fileName,
            buildId = buildId,
        )
    }

    private fun parseMemoryMapping(bytes: ByteArray): ParsedMemoryMapping {
        val input = CodedInputStream.newInstance(bytes)
        var beginAddress = 0L
        var endAddress = 0L
        var mappingName = ""
        var buildId = ""
        var loadBias = 0L
        while (true) {
            val tag = input.readTag()
            if (tag == 0) {
                break
            }
            when (WireFormat.getTagFieldNumber(tag)) {
                1 -> beginAddress = input.readUInt64()
                2 -> endAddress = input.readUInt64()
                7 -> mappingName = input.readStringRequireUtf8()
                8 -> buildId = input.readStringRequireUtf8()
                9 -> loadBias = input.readUInt64()
                else -> input.skipField(tag)
            }
        }
        return ParsedMemoryMapping(
            beginAddress = beginAddress,
            endAddress = endAddress,
            mappingName = mappingName,
            buildId = buildId,
            loadBias = loadBias,
        )
    }

    private fun extractLengthDelimitedMessages(bytes: ByteArray): List<ByteArray> {
        val nested = mutableListOf<ByteArray>()
        val input = CodedInputStream.newInstance(bytes)
        try {
            while (true) {
                val tag = input.readTag()
                if (tag == 0) {
                    break
                }
                if (WireFormat.getTagWireType(tag) == WireFormat.WIRETYPE_LENGTH_DELIMITED) {
                    nested.add(input.readBytes().toByteArray())
                } else {
                    input.skipField(tag)
                }
            }
        } catch (_: IOException) {
            // Truncated; return the payloads read so far.
        }
        return nested
    }
}
