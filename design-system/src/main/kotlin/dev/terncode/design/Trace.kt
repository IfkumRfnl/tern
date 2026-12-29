package dev.terncode.design

import android.os.Trace

/** A synchronous section of the Android system trace. */
inline fun <T> traceSection(name: String, work: () -> T): T {
    Trace.beginSection(name)
    try {
        return work()
    } finally {
        Trace.endSection()
    }
}
