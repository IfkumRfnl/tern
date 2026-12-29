package dev.terncode

import android.app.Application
import android.content.Context
import dev.terncode.design.tokens.Fonts
import dev.terncode.live.CrashLog
import dev.terncode.shell.AppModel

/** No work on the main thread here, ever (plan 2.5). */
class TernApp : Application() {
    /** Before the content providers, so that their time on the main thread is time these threads already use. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        CrashLog.watch(this)
        Fonts.preload(this)
        Thread({ AppModel.warm(this) }, "tern-start").start()
    }
}
