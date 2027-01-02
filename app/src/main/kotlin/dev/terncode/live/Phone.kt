package dev.terncode.live

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.terncode.BuildConfig
import dev.terncode.connect.ProofKey
import dev.terncode.design.project.ProjectIcons
import dev.terncode.design.tokens.ClockStyle
import dev.terncode.design.traceSection
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.row.RowChoices
import dev.terncode.feature.voice.AloudChoices
import dev.terncode.feature.voice.VoiceChoices
import dev.terncode.design.tokens.PhoneAccent
import dev.terncode.feature.settings.Prefs
import dev.terncode.feature.thread.ThreadChoices
import dev.terncode.feature.thread.ThreadTails
import dev.terncode.feature.thread.ToolVisibility
import dev.terncode.feature.thread.sync.TAIL_VERSION
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.keys.PhoneKeys
import dev.terncode.net.NetTimes
import dev.terncode.store.LaunchScreen
import dev.terncode.store.ThreadTail
import dev.terncode.store.android.AndroidStoreFiles
import dev.terncode.widgets.HomeWidgets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The backend on a phone: its files, its keys, its main thread, its network and whether anybody looks at the app. */
internal class Phone(private val app: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val files = AndroidStoreFiles(app)
    private val keys by lazy { PhoneKeys(app) }
    private var isStarted = false
    private var startedInBackground = false

    val backend = Backend(
        BackendPorts(
            files, app.noBackupFilesDir, BackendKeys({ Timed(keys.proof) }, { keys.storage() }, { keys.reset() }),
            main = { work -> handler.post(work) },
            isMain = { Looper.myLooper() == Looper.getMainLooper() },
            // Of which kind, and no more: a message can have a user's text or a path in it.
            problem = { what, e ->
                Log.w(TAG, "$what: ${e.javaClass.name}")
                ProblemLog.add(what, e)
            },
            policy = HostPolicy.of(BuildConfig.BUILD_TYPE, BuildConfig.REAL_MACHINES),
            connect = BuildConfig.T3_CONNECT,
            prepare = { picked, file -> prepare(picked, file, resizes()) },
            cache = app.cacheDir,
            model = Build.MODEL.filter { it in ' '..'~' }.take(40),
            diedByItself = { LastEnd.twice(LastEnd.recent(app)) },
        ),
    )

    /** Only the build that is released has releases to look for. */
    val update = if (BuildConfig.BUILD_TYPE == "release") AppUpdate(app, backend.prefs) else null

    private fun resizes(): Boolean = backend.prefs.prefs.value.resizesImages

    /** How long the Keystore takes: the numbers that docs/decisions/009 asks for. */
    private class Timed(private val key: ProofKey) : ProofKey by key {
        override fun sign(input: ByteArray): ByteArray {
            val from = System.nanoTime()
            return key.sign(input).also { Evidence.note("key_signed") { mapOf("ms" to (System.nanoTime() - from) / 1_000_000) } }
        }
    }

    /** Off the main thread, before the first frame. */
    fun load() {
        // In every build: hashed ids and timings only, so the network can be timed where it is slow (2026-12-02).
        Evidence.sink = { Log.i(EVIDENCE, it) }
        NetTimes.sink = { Log.i(NET, "${Evidence.now()} $it") }
        traceSection("tern load") {
            ProjectIcons.source = backend.icons
            ClockStyle.is24 = android.text.format.DateFormat.is24HourFormat(app)
            PhoneAccent.read(app)
            backend.load()
            choose(backend.prefs.prefs.value)
        }
        Evidence.note("loaded")
    }

    /** What the features keep of the user's choices. */
    private fun choose(p: Prefs) {
        ThreadChoices.tools = when (p.tools) {
            "Failed" -> ToolVisibility.Failed
            "None" -> ToolVisibility.None
            "Answers" -> ToolVisibility.Answers
            else -> ToolVisibility.All
        }
        ThreadChoices.wraps = p.wraps
        ThreadChoices.draws = p.draws
        ThreadChoices.codeScale = p.codeText
        ThreadChoices.opensAtLast = p.opensAtLast
        ThreadChoices.streamTicks = p.streamTicks
        ThreadChoices.machineName = { id -> backend.machine(id)?.name }
        RowChoices.compact = p.compactRows
        RowChoices.workingSection = p.workingSection
        RowChoices.limitsUsed = p.limitsUsed
        quiet.execute { UsageWidget.count(app, p.limitsUsed) }
        VoiceChoices.dictates = p.dictates
        VoiceChoices.readsAloud = AloudChoices.decode(p.readAloud).isOn
        RowLayouts.choose(p)
        backend.inbox.scopes(Scope.entries.filter { it == Scope.Threads || it.label !in p.hiddenScopes })
    }

    /** The user wants to be notified: the machines are followed with no window too, also after Android made the process anew. */
    val staysConnected: Boolean get() = backend.prefs.prefs.value.notifies

    /**
     * As soon as the cache is read, before the first frame: the network is what the user waits for, and most of a connection
     * is waiting for the other end (measured 2026-12-02: 0.38 s were lost when it began after the first frame).
     */
    @Synchronized
    fun connect(background: Boolean = false) {
        if (!background && startedInBackground) {
            startedInBackground = false
            backend.foreground()
        }
        if (isStarted) return
        isStarted = true
        if (background) {
            startedInBackground = true
            backend.stays = staysConnected
            backend.background()
        }
        readAhead()
        Thread({
            traceSection("tern start") {
                watchNetwork()
                try {
                    backend.start()
                } catch (e: Exception) {
                    Log.w(TAG, "start: ${e.javaClass.name}")
                }
                watch.follow()
            }
            Evidence.note("started")
            isConnected.set(true)
            if (isDrawn.get()) handler.post(::outsideOnce)
        }, "tern-backend").apply { priority = Thread.NORM_PRIORITY }.start()
    }

    /** Main thread, once the inbox has been drawn: what else the app shows of itself. */
    fun start() {
        connect()
        if (!isDrawn.compareAndSet(false, true)) return
        // The first window can have come before anybody followed the windows.
        watch.came()
        CameraFile.clean(app)
        // Not before the backend has started; if it has not yet, it posts this itself.
        if (isConnected.get()) outsideOnce()
    }

    private val isDrawn = AtomicBoolean(false)
    private val isConnected = AtomicBoolean(false)
    private val isOutside = AtomicBoolean(false)

    private fun outsideOnce() {
        if (isOutside.compareAndSet(false, true)) outside()
    }

    private val quiet = Executors.newSingleThreadExecutor { Thread(it, "tern-outside").apply { isDaemon = true } }
    val shortcuts = Shortcuts(app, quiet) { backend.prefs.shortcuts(it) }

    /** What other places show of the app: the widget, the shortcuts of its icon. */
    private fun outside() {
        // Presence tells only of those who come back.
        update?.came()
        shortcuts.kept(backend.prefs.shortcuts)
        shortcuts.show()
        backend.removed = { handler.post { shortcuts.forget(it) } }
        HomeWidgets.start(app, backend)
        val show = Runnable {
            val sections = backend.inbox.state.value.sections.map { it.bucket to it.rows }
            quiet.execute { ThreadsWidget.show(app, sections) }
        }
        backend.inbox.observe {
            handler.removeCallbacks(show)
            handler.postDelayed(show, OUTSIDE_MILLIS)
        }
        show.run()
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch { backend.prefs.prefs.collect(::choose) }
        Vitals(backend, CoroutineScope(SupervisorJob() + Dispatchers.Default)) { all -> quiet.execute { UsageWidget.show(app, all) } }.follow()
        BranchPulls(backend, CoroutineScope(SupervisorJob() + Dispatchers.Default)).follow()
    }

    /** The latest of the threads that are likely opened next is ready for their first frame ([ReadAhead]). */
    private fun readAhead() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
        val manager = app.getSystemService(ConnectivityManager::class.java)
        backend.inbox.mayReadAhead = { backend.inFront.value && (manager?.activeNetwork == null || !manager.isActiveNetworkMetered) }
        backend.inbox.cameAhead = { key, state ->
            val at = backend.inbox.row(key)?.time?.activityAt
            scope.launch {
                try {
                    ThreadTails.of(state, key.threadId)?.let { tails(key).write(it) }
                    if (at != null) backend.latest.put(key, at)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "read ahead: ${e.javaClass.name}")
                }
            }
        }
    }

    private fun watchNetwork() {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            val first = manager.activeNetwork
            val watch = NetworkWatch(first)
            if (first == null) backend.networkLost()
            manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (watch.available(network)) backend.networkChanged()
                }

                override fun onLost(network: Network) {
                    if (watch.lost(network)) backend.networkLost()
                }
            })
        } catch (e: RuntimeException) {
            // Without callbacks there may never be an online report. Fall back to timed retries.
            backend.networkChanged()
            Log.w(TAG, "watch the network: ${e.javaClass.name}")
        }
    }

    /** Notifications while the app is away. */
    private val watch = AwayWatch(app, backend, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    private val rest = Runnable { backend.rest() }
    private val activity = ClientActivity(CoroutineScope(SupervisorJob() + Dispatchers.Default), "mobile-${java.util.UUID.randomUUID()}") { backend.allCalls() }

    fun follow(application: Application, screen: () -> LaunchScreen) = application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        private val presence = Presence(
            // Also when the app was left before it was up: what starts later must know that somebody looks.
            came = {
                backend.foreground()
                update?.came()
                activity.front(true)
            },
            left = {
                watch.left()
                update?.left(backend.prefs.prefs.value)
                activity.front(false)
                backend.background(screen())
                handler.postDelayed(rest, REST_MILLIS)
            },
        )

        override fun onActivityStarted(activity: Activity) {
            // The user may have changed them meanwhile.
            PhoneAccent.read(activity)
            ClockStyle.is24 = android.text.format.DateFormat.is24HourFormat(activity)
            handler.removeCallbacks(rest)
            watch.came()
            presence.started()
        }

        override fun onActivityStopped(activity: Activity) = presence.stopped()

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) {
            update?.resumed()
        }

        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    })

    fun tails(key: ThreadKey): TailStore = object : TailStore {
        override fun read(): StoredTail? = try {
            files.tail(key.environmentId, key.threadId, TAIL_VERSION)?.let { StoredTail(it.sequence, it.renderVersion.toInt(), it.payload, it.scrollAnchor) }
        } catch (_: RuntimeException) {
            null
        }

        override fun write(tail: StoredTail) {
            backend.saveTail(key, ThreadTail(tail.sequence, tail.codecVersion.toLong(), tail.scrollAnchor, tail.payload))
        }
    }

    private companion object {
        const val OUTSIDE_MILLIS = 2_000L
        const val TAG = "tern"
        const val EVIDENCE = "TC_EVIDENCE"
        const val NET = "TC_NET"
        const val REST_MILLIS = 60_000L
    }
}
