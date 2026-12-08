package com.grafana.faro.reactnative

import android.app.ApplicationExitInfo
import android.os.Build
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Reads and normalizes ApplicationExitInfo trace streams into text tombstones.
 */
internal object ApplicationExitTraceReader {

    private const val TAG = "FaroCrashReporter"
    /**
     * Bytes read to detect the trace format and to build a text trace. A protobuf tombstone is not
     * limited by this; it is parsed from the stream.
     */
    private const val TEXT_TRACE_BYTES = 512 * 1024
    private const val MAX_TRACE_LINES = 200

    data class ParsedExitTrace(
        val text: String,
        val signal: String = "",
        val source: TraceSource = TraceSource.NONE,
    )

    enum class TraceSource {
        NONE,
        TEXT_STREAM,
        PROTOBUF_TOMBSTONE,
        CACHED_NATIVE,
    }

    fun read(exitInfo: ApplicationExitInfo): ParsedExitTrace {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ParsedExitTrace("")
        }

        return try {
            val traceInputStream = exitInfo.traceInputStream ?: return ParsedExitTrace("")
            val expectsProtobufTombstone = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                exitInfo.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
            traceInputStream.use { readTrace(it, expectsProtobufTombstone) }
        } catch (error: Exception) {
            Log.w(TAG, "Failed to read ApplicationExitInfo trace: ${error.message}")
            ParsedExitTrace("")
        } catch (_: OutOfMemoryError) {
            // The buffers are local to this read, so the heap recovers once they are dropped. Without
            // this catch the error would crash the app on every launch until the exit ages out.
            Log.w(TAG, "Out of memory while reading ApplicationExitInfo trace; skipping it")
            ParsedExitTrace("")
        }
    }

    /**
     * Reads a trace stream. A text trace is cut to its first [TEXT_TRACE_BYTES]. When
     * [expectsProtobufTombstone] is set and the stream is not text, the whole stream is parsed as
     * a tombstone protobuf. Does not close [input].
     */
    internal fun readTrace(input: InputStream, expectsProtobufTombstone: Boolean): ParsedExitTrace {
        val stream = BufferedInputStream(input)
        stream.mark(TEXT_TRACE_BYTES)
        val prefix = readPrefix(stream, TEXT_TRACE_BYTES)
        if (prefix.isEmpty()) {
            return ParsedExitTrace("")
        }

        val asText = decodeUtf8(prefix)
        if (TombstoneBacktraceFormatter.looksLikeTextTombstone(asText)) {
            Log.i(TAG, "[Faro crash native] Using text tombstone from ApplicationExitInfo (${asText.lineCount()} lines)")
            return ParsedExitTrace(
                text = trimTraceLines(asText),
                source = TraceSource.TEXT_STREAM,
            )
        }

        if (expectsProtobufTombstone) {
            stream.reset()
            return parseProtobufTombstone(stream, prefix)
        }

        if (asText.isNotBlank()) {
            return ParsedExitTrace(
                text = trimTraceLines(asText),
                source = TraceSource.TEXT_STREAM,
            )
        }

        return ParsedExitTrace("")
    }

    private fun parseProtobufTombstone(stream: InputStream, prefix: ByteArray): ParsedExitTrace {
        // The prefix covers the wrapped tombstone format, which the stream parser does not handle.
        // A full prefix may be followed by more bytes, so it may end before the crashing thread.
        val parsed = TombstoneWireParser.parse(stream)
            ?: TombstoneWireParser.parse(prefix, truncated = prefix.size >= TEXT_TRACE_BYTES)
        if (parsed == null) {
            Log.w(TAG, "[Faro crash native] Failed to parse tombstone protobuf")
            return ParsedExitTrace("")
        }

        val formatted = TombstoneBacktraceFormatter.format(parsed)
        if (formatted.text.isBlank()) {
            Log.w(TAG, "[Faro crash native] Tombstone protobuf parsed but backtrace was empty")
            return ParsedExitTrace("")
        }

        Log.i(
            TAG,
            "[Faro crash native] Decoded tombstone protobuf (${formatted.text.lineCount()} lines, signal=${formatted.signal})",
        )
        return ParsedExitTrace(
            text = trimTraceLines(formatted.text),
            signal = formatted.signal,
            source = TraceSource.PROTOBUF_TOMBSTONE,
        )
    }

    /** Reads up to [maxBytes] from [input]. */
    private fun readPrefix(input: InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val read = input.read(chunk, 0, minOf(chunk.size, maxBytes - total))
            if (read <= 0) {
                break
            }
            buffer.write(chunk, 0, read)
            total += read
        }
        return buffer.toByteArray()
    }

    private fun decodeUtf8(bytes: ByteArray): String {
        if (bytes.isEmpty()) {
            return ""
        }
        if (bytes.any { it == 0.toByte() }) {
            return ""
        }
        return bytes.toString(Charsets.UTF_8).trim()
    }

    private fun trimTraceLines(text: String): String {
        return text.lineSequence()
            .take(MAX_TRACE_LINES)
            .joinToString("\n")
            .trim()
    }

    private fun String.lineCount(): Int {
        if (isEmpty()) {
            return 0
        }
        return lines().size
    }
}
