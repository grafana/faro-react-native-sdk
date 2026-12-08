package com.grafana.faro.reactnative

import com.grafana.faro.reactnative.TombstoneFixtures.largeTombstone
import com.grafana.faro.reactnative.TombstoneFixtures.mappings
import com.grafana.faro.reactnative.TombstoneFixtures.thread
import com.grafana.faro.reactnative.tombstone.TombstoneProtos
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApplicationExitTraceReaderTest {

    private val crashTid = TombstoneFixtures.CRASH_TID

    @Test
    fun readTrace_decodesTombstoneLargerThanTextPrefix() {
        val bytes = largeTombstone().toByteArray()
        assertTrue("fixture must exceed the 512 KiB text prefix", bytes.size > 2 * 1024 * 1024)

        val trace = ApplicationExitTraceReader.readTrace(
            ByteArrayInputStream(bytes),
            expectsProtobufTombstone = true,
        )

        assertEquals(ApplicationExitTraceReader.TraceSource.PROTOBUF_TOMBSTONE, trace.source)
        assertEquals("SIGSEGV (11)", trace.signal)
        assertTrue(trace.text.contains("pid: 1000, tid: $crashTid, name: mqt_js"))
        assertTrue(trace.text.contains("#00 pc 0000000000001234  /data/app/lib/arm64-v8a/libcrash.so (crash_here+8)"))
        assertFalse(trace.text.contains("libother.so"))
    }

    @Test
    fun parse_decodesOnlyTheCrashingThreadAndOneFallback() {
        val parsed = TombstoneWireParser.parse(ByteArrayInputStream(largeTombstone().toByteArray()))

        assertNotNull(parsed)
        assertEquals(setOf(1, crashTid), parsed!!.threads.keys)
        assertEquals(2_000, parsed.memoryMappings.size)
    }

    @Test
    fun readTrace_fallsBackToAnotherThreadWhenCrashingThreadIsMissing() {
        val tombstone = TombstoneProtos.Tombstone.newBuilder()
            .setArch(TombstoneProtos.Architecture.ARM64)
            .setPid(1000)
            .setTid(crashTid)
            .putThreads(7, thread(7, "worker", "/data/app/lib/arm64-v8a/libother.so"))
            .build()

        val trace = ApplicationExitTraceReader.readTrace(
            ByteArrayInputStream(tombstone.toByteArray()),
            expectsProtobufTombstone = true,
        )

        assertEquals(ApplicationExitTraceReader.TraceSource.PROTOBUF_TOMBSTONE, trace.source)
        assertTrue(trace.text.contains("libother.so"))
    }

    @Test
    fun parse_stopsAtByteLimitInsteadOfReadingForever() {
        val endless = object : java.io.InputStream() {
            override fun read(): Int = 0x7a // field 15, length-delimited: an endless run of unknown fields
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                java.util.Arrays.fill(b, off, off + len, 0x7a.toByte())
                return len
            }
        }

        assertEquals(null, TombstoneWireParser.parse(endless))
    }

    @Test
    fun parse_keepsCrashingThreadFromTruncatedTombstone() {
        val tombstone = TombstoneProtos.Tombstone.newBuilder()
            .setArch(TombstoneProtos.Architecture.ARM64)
            .setPid(1000)
            .setTid(crashTid)
            .setSignalInfo(TombstoneProtos.Signal.newBuilder().setName("SIGABRT").setNumber(6))
            .putThreads(crashTid, thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
            .addAllMemoryMappings(mappings(2_000))
            .build()
            .toByteArray()

        val parsed = TombstoneWireParser.parse(tombstone.copyOf(tombstone.size / 2))

        assertNotNull(parsed)
        assertEquals("SIGABRT", parsed!!.signalName)
        assertEquals(setOf(crashTid), parsed.threads.keys)
    }

    @Test
    fun parse_skipsAFieldLargerThanTheFieldCapWithoutCopyingIt() {
        // A 2 MiB signal message before the thread: over the 1 MiB field cap, so it is skipped and
        // parsing continues to the thread.
        val signal = TombstoneProtos.Signal.newBuilder().setName("SIGSEGV").setNumber(11).build().toByteArray() +
            lengthDelimited(field = 15, payload = ByteArray(2 * 1024 * 1024))
        val tombstone = lengthDelimited(field = 10, payload = signal) + crashingThreadOnly()

        val parsed = TombstoneWireParser.parse(ByteArrayInputStream(tombstone))

        assertNotNull(parsed)
        assertEquals(setOf(crashTid), parsed!!.threads.keys)
        assertEquals("", parsed.signalName)
    }

    @Test
    fun parse_skipsAnAbortMessageLargerThanTheFieldCap() {
        val tombstone = lengthDelimited(field = 14, payload = ByteArray(2 * 1024 * 1024) { 'a'.code.toByte() }) +
            crashingThreadOnly()

        val parsed = TombstoneWireParser.parse(ByteArrayInputStream(tombstone))

        assertNotNull(parsed)
        assertEquals(setOf(crashTid), parsed!!.threads.keys)
        assertEquals("", parsed.abortMessage)
    }

    @Test
    fun parse_keepsTheCrashWhenTheAbortMessageIsNotValidUtf8() {
        val invalidUtf8 = byteArrayOf('b'.code.toByte(), 0xC3.toByte(), 0x28, 'd'.code.toByte())
        val tombstone = lengthDelimited(field = 14, payload = invalidUtf8) + crashingThreadOnly()

        val parsed = TombstoneWireParser.parse(ByteArrayInputStream(tombstone))

        assertNotNull(parsed)
        assertEquals(setOf(crashTid), parsed!!.threads.keys)
        assertTrue(parsed.abortMessage.startsWith("b"))
        assertTrue(parsed.abortMessage.endsWith("(d"))
    }

    @Test
    fun readTrace_doesNotReportAnotherThreadWhenTheCrashingThreadIsTooLarge() {
        val oversizedCrashThread = TombstoneProtos.Thread.newBuilder()
            .mergeFrom(thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
            .setName("x".repeat(2 * 1024 * 1024))
            .build()
        val tombstone = TombstoneProtos.Tombstone.newBuilder()
            .setArch(TombstoneProtos.Architecture.ARM64)
            .setPid(1000)
            .setTid(crashTid)
            .putThreads(7, thread(7, "worker", "/data/app/lib/arm64-v8a/libother.so"))
            .build()
            .toByteArray() +
            TombstoneProtos.Tombstone.newBuilder().putThreads(crashTid, oversizedCrashThread).build().toByteArray()

        assertEquals(null, TombstoneWireParser.parse(ByteArrayInputStream(tombstone)))
        val trace = ApplicationExitTraceReader.readTrace(
            ByteArrayInputStream(tombstone),
            expectsProtobufTombstone = true,
        )
        assertEquals("", trace.text)
    }

    @Test
    fun readTrace_doesNotReportAWorkerWhenTheRetryPrefixEndsRightAfterIt() {
        // tid, padding, then a worker that ends exactly at the 512 KiB prefix, then an oversized
        // crashing thread. The stream parse rejects it; the prefix retry must not report the worker.
        val head = TombstoneProtos.Tombstone.newBuilder().setArch(TombstoneProtos.Architecture.ARM64).setPid(1000)
            .setTid(crashTid).build().toByteArray()
        val worker = TombstoneProtos.Tombstone.newBuilder()
            .putThreads(7, thread(7, "worker", "/data/app/lib/arm64-v8a/libother.so")).build().toByteArray()
        val prefixBytes = 512 * 1024
        val padding = lengthDelimited(field = 15, payload = ByteArray(prefixBytes - head.size - worker.size - 4))
        val oversizedCrashThread = TombstoneProtos.Thread.newBuilder()
            .mergeFrom(thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
            .setName("x".repeat(2 * 1024 * 1024))
            .build()
        val crash = TombstoneProtos.Tombstone.newBuilder().putThreads(crashTid, oversizedCrashThread).build().toByteArray()
        val tombstone = head + padding + worker + crash
        assertEquals("worker must end exactly at the prefix", prefixBytes, head.size + padding.size + worker.size)

        val trace = ApplicationExitTraceReader.readTrace(
            ByteArrayInputStream(tombstone),
            expectsProtobufTombstone = true,
        )

        assertEquals("", trace.text)
    }

    @Test
    fun readTrace_doesNotReportAWorkerWhenTidComesAfterAnOversizedCrashingThread() {
        // Valid protobuf order, though not what Android writes: threads first, tid last.
        val oversizedCrashThread = TombstoneProtos.Thread.newBuilder()
            .mergeFrom(thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
            .setName("x".repeat(2 * 1024 * 1024))
            .build()
        val tombstone = TombstoneProtos.Tombstone.newBuilder()
            .putThreads(7, thread(7, "worker", "/data/app/lib/arm64-v8a/libother.so")).build().toByteArray() +
            TombstoneProtos.Tombstone.newBuilder().putThreads(crashTid, oversizedCrashThread).build().toByteArray() +
            TombstoneProtos.Tombstone.newBuilder().setPid(1000).setTid(crashTid).build().toByteArray()

        assertEquals(null, TombstoneWireParser.parse(ByteArrayInputStream(tombstone)))
        val trace = ApplicationExitTraceReader.readTrace(
            ByteArrayInputStream(tombstone),
            expectsProtobufTombstone = true,
        )
        assertEquals("", trace.text)
    }

    @Test
    fun readTrace_doesNotReportAWorkerWhenTheStreamEndsInsideTheCrashingThreadEntry() {
        // tid, a worker, then the crashing thread's entry cut off right after its key: no stack.
        val head = TombstoneProtos.Tombstone.newBuilder().setArch(TombstoneProtos.Architecture.ARM64).setPid(1000)
            .setTid(crashTid)
            .putThreads(7, thread(7, "worker", "/data/app/lib/arm64-v8a/libother.so"))
            .build()
            .toByteArray()
        val crash = TombstoneProtos.Tombstone.newBuilder()
            .putThreads(crashTid, thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
            .build()
            .toByteArray()
        val entry = com.google.protobuf.CodedInputStream.newInstance(crash)
        entry.readTag() // threads
        entry.readRawVarint32() // entry length
        entry.readTag() // key
        assertEquals(crashTid, entry.readUInt32())
        val tombstone = head + crash.copyOf(entry.totalBytesRead)

        assertEquals(null, TombstoneWireParser.parse(ByteArrayInputStream(tombstone)))
        val trace = ApplicationExitTraceReader.readTrace(
            ByteArrayInputStream(tombstone),
            expectsProtobufTombstone = true,
        )
        assertEquals("", trace.text)
    }

    /** tid, then the crashing thread, serialized after whatever the caller puts in front. */
    private fun crashingThreadOnly(): ByteArray = TombstoneProtos.Tombstone.newBuilder()
        .setTid(crashTid)
        .putThreads(crashTid, thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
        .build()
        .toByteArray()

    @Test
    fun parse_capsTheNumberOfMemoryMappings() {
        val tombstone = TombstoneProtos.Tombstone.newBuilder()
            .setTid(crashTid)
            .putThreads(crashTid, thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
            .addAllMemoryMappings(mappings(25_000))
            .build()

        val parsed = TombstoneWireParser.parse(ByteArrayInputStream(tombstone.toByteArray()))

        assertNotNull(parsed)
        assertEquals(20_000, parsed!!.memoryMappings.size)
    }

    private fun lengthDelimited(field: Int, payload: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val coded = com.google.protobuf.CodedOutputStream.newInstance(out)
        coded.writeByteArray(field, payload)
        coded.flush()
        return out.toByteArray()
    }

    @Test
    fun readTrace_keepsTextTombstone() {
        val text = """
            *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
            signal 11 (SIGSEGV)
            backtrace:
                  #00 pc 0000000000001234  /system/lib64/libc.so (abort+164)
        """.trimIndent()

        val trace = ApplicationExitTraceReader.readTrace(
            ByteArrayInputStream(text.toByteArray()),
            expectsProtobufTombstone = true,
        )

        assertEquals(ApplicationExitTraceReader.TraceSource.TEXT_STREAM, trace.source)
        assertEquals(text, trace.text)
    }
}
