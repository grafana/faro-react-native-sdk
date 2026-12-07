package com.grafana.faro.reactnative

import android.app.ApplicationExitInfo
import com.grafana.faro.reactnative.tombstone.TombstoneProtos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [31])
class ApplicationExitTraceReaderTest {

    @Test
    fun read_decodesNativeTombstoneLargerThan512KiB() {
        val thread = TombstoneProtos.Thread.newBuilder()
            .setId(123)
            .addCurrentBacktrace(
                TombstoneProtos.BacktraceFrame.newBuilder()
                    .setPc(0x1234)
                    .setFileName("/data/app/lib/arm64-v8a/libappmodules.so"),
            )
            .build()
        val mapping = TombstoneProtos.MemoryMapping.newBuilder()
            .setMappingName("a".repeat(1024))
            .build()
        val bytes = TombstoneProtos.Tombstone.newBuilder()
            .setTid(123)
            .setSignalInfo(TombstoneProtos.Signal.newBuilder().setName("SIGSEGV").setNumber(11))
            .putThreads(123, thread)
            .addAllMemoryMappings(List(1024) { mapping })
            .build()
            .toByteArray()
        assertTrue(bytes.size > 1024 * 1024)

        val exitInfo = ApplicationExitInfoBuilder.newBuilder()
            .setReason(ApplicationExitInfo.REASON_CRASH_NATIVE)
            .setTraceInputStream(bytes.inputStream())
            .build()

        val trace = ApplicationExitTraceReader.read(exitInfo)

        assertEquals(ApplicationExitTraceReader.TraceSource.PROTOBUF_TOMBSTONE, trace.source)
        assertEquals("SIGSEGV (11)", trace.signal)
        assertTrue(trace.text.contains("libappmodules.so"))
    }
}
