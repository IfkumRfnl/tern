package dev.terncode.sync

/**
 * The clock of the process. Java's stands still while an Android phone sleeps, and a message must not look young after a
 * night; Android has one that does not, which is only found by its name here.
 */
internal object Elapsed {
    val millis: () -> Long = ofAndroid() ?: { System.nanoTime() / 1_000_000 }

    private fun ofAndroid(): (() -> Long)? = try {
        val method = Class.forName("android.os.SystemClock").getMethod("elapsedRealtime")
        val ask = { method.invoke(null) as Long }
        // The stubs of a unit test answer nothing, or 0.
        if (ask() > 0) ask else null
    } catch (_: Exception) {
        null
    }
}
