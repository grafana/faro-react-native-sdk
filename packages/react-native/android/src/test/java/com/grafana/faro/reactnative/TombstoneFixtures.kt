package com.grafana.faro.reactnative

import com.grafana.faro.reactnative.tombstone.TombstoneProtos

/** Tombstone protobufs for tests, built with the generated test schema. */
internal object TombstoneFixtures {

    const val CRASH_TID = 4242

    /** Crashing thread serialized last, after many large threads, then many memory mappings (~2.3 MB). */
    fun largeTombstone(): TombstoneProtos.Tombstone {
        val builder = TombstoneProtos.Tombstone.newBuilder()
            .setArch(TombstoneProtos.Architecture.ARM64)
            .setPid(1000)
            .setTid(CRASH_TID)
            .setSignalInfo(TombstoneProtos.Signal.newBuilder().setName("SIGSEGV").setNumber(11))
        for (tid in 1..120) {
            builder.putThreads(tid, thread(tid, "worker-$tid", "/data/app/lib/arm64-v8a/libother.so", frames = 60))
        }
        builder.putThreads(CRASH_TID, thread(CRASH_TID, "mqt_js", "/data/app/lib/arm64-v8a/libcrash.so"))
        builder.addAllMemoryMappings(mappings(2_000))
        return builder.build()
    }

    fun thread(id: Int, name: String, library: String, frames: Int = 3): TombstoneProtos.Thread {
        val builder = TombstoneProtos.Thread.newBuilder().setId(id).setName(name)
        for (index in 0 until frames) {
            builder.addCurrentBacktrace(
                TombstoneProtos.BacktraceFrame.newBuilder()
                    .setPc(0x1234L + index)
                    .setFileName(library)
                    .setFunctionName(
                        if (index == 0 && library.endsWith("libcrash.so")) "crash_here" else "_ZN8facebook5react" + "x".repeat(200),
                    )
                    .setFunctionOffset(8)
                    .setBuildId("0123456789abcdef0123456789abcdef01234567"),
            )
        }
        return builder.build()
    }

    fun mappings(count: Int): List<TombstoneProtos.MemoryMapping> = (0 until count).map { index ->
        TombstoneProtos.MemoryMapping.newBuilder()
            .setBeginAddress(0x7000_0000L + index * 0x1000L)
            .setEndAddress(0x7000_1000L + index * 0x1000L)
            .setMappingName("/data/app/~~abcdef/lib/arm64-v8a/libmapping$index.so")
            .setBuildId("0123456789abcdef0123456789abcdef01234567")
            .build()
    }
}
