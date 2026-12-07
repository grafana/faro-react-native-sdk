package com.grafana.faro.reactnative

import com.grafana.faro.reactnative.tombstone.TombstoneProtos
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApplicationExitTraceReaderTest {

    private val crashTid = 4242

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

    /** Crashing thread serialized last, after many large threads, then many memory mappings. */
    private fun largeTombstone(): TombstoneProtos.Tombstone {
        val builder = TombstoneProtos.Tombstone.newBuilder()
            .setArch(TombstoneProtos.Architecture.ARM64)
            .setPid(1000)
            .setTid(crashTid)
            .setSignalInfo(TombstoneProtos.Signal.newBuilder().setName("SIGSEGV").setNumber(11))
        for (tid in 1..120) {
            builder.putThreads(tid, thread(tid, "worker-$tid", "/data/app/lib/arm64-v8a/libother.so", frames = 60))
        }
        builder.putThreads(crashTid, thread(crashTid, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
        builder.addAllMemoryMappings(mappings(2_000))
        return builder.build()
    }

    private fun thread(id: Int, name: String, library: String, frames: Int = 3): TombstoneProtos.Thread {
        val builder = TombstoneProtos.Thread.newBuilder().setId(id).setName(name)
        for (index in 0 until frames) {
            builder.addCurrentBacktrace(
                TombstoneProtos.BacktraceFrame.newBuilder()
                    .setPc(0x1234L + index)
                    .setFileName(library)
                    .setFunctionName(if (index == 0 && library.endsWith("libcrash.so")) "crash_here" else "_ZN8facebook5react" + "x".repeat(200))
                    .setFunctionOffset(8)
                    .setBuildId("0123456789abcdef0123456789abcdef01234567"),
            )
        }
        return builder.build()
    }

    private fun mappings(count: Int): List<TombstoneProtos.MemoryMapping> = (0 until count).map { index ->
        TombstoneProtos.MemoryMapping.newBuilder()
            .setBeginAddress(0x7000_0000L + index * 0x1000L)
            .setEndAddress(0x7000_1000L + index * 0x1000L)
            .setMappingName("/data/app/~~abcdef/lib/arm64-v8a/libmapping$index.so")
            .setBuildId("0123456789abcdef0123456789abcdef01234567")
            .build()
    }
}
