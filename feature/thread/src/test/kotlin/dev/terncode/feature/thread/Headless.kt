package dev.terncode.feature.thread

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.hapticfeedback.HapticFeedback
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.reflect.Proxy
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

/** What was composed: composables that ran, layout nodes that were made, and the modifiers on all nodes there are. */
data class Counts(val composables: Int, val made: Int, val nodes: Int, val modifiers: Int) {
    override fun toString() = "$composables composables, $made new nodes ($nodes nodes with $modifiers modifiers in all)"
}

/**
 * As in the composer's tests. Composes real UI without a screen: nothing is measured or drawn, but composition is the real one, frame by frame.
 * Counts say what a frame composes; they are not milliseconds of a phone.
 */
class Headless(content: @Composable () -> Unit) : AutoCloseable {
    private val clock = BroadcastFrameClock()
    private val waits = FrameTime()
    private val scope = CoroutineScope(waits + clock + Job())
    private val recomposer = Recomposer(scope.coroutineContext)
    private val root = Node(Unit)
    private val applier = CountingApplier(root)
    private val composition = Composition(applier, recomposer)
    private var time = 0L
    private var ran = 0

    init {
        trace { ran++ }
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        composition.setContent { Locals(content) }
    }

    /** What the last composition or frame did. Starts again. */
    fun take(): Counts {
        val all = applier.all(root)
        return Counts(ran, applier.made, all.size, all.sumOf { it.modifiers() }).also {
            ran = 0
            applier.made = 0
        }
    }

    /** One frame at 120 Hz. */
    fun frame() {
        Snapshot.sendApplyNotifications()
        time += 8_333_333
        waits.passTo(time / 1_000_000)
        clock.sendFrame(time)
        Snapshot.sendApplyNotifications()
    }

    fun frames(n: Int) = repeat(n) { frame() }

    override fun close() {
        composition.dispose()
        recomposer.cancel()
        scope.cancel()
        trace(null)
    }
}

/** A delay ends with a frame. By the real clock it would end on another thread, in the middle of whatever is composed here. */
@OptIn(InternalCoroutinesApi::class)
private class FrameTime : CoroutineDispatcher(), Delay {
    private val waiting = ArrayList<Pair<Long, CancellableContinuation<Unit>>>()
    private var now = 0L

    override fun isDispatchNeeded(context: CoroutineContext) = false
    override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        waiting += now + timeMillis to continuation
    }

    fun passTo(millis: Long) {
        now = millis
        val over = waiting.filter { it.first <= now }
        waiting -= over.toSet()
        over.forEach { (_, c) -> if (c.isActive) c.resume(Unit) }
    }
}

@OptIn(InternalComposeTracingApi::class)
private fun trace(ran: (() -> Unit)?) = Composer.setTracer(
    object : CompositionTracer {
        override fun isTraceInProgress() = ran != null
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            ran?.invoke()
        }
        override fun traceEventEnd() = Unit
    },
)

/** Nothing is measured, so a resolver is never asked. */
private val NoFonts = Proxy.newProxyInstance(
    FontFamily.Resolver::class.java.classLoader, arrayOf(FontFamily.Resolver::class.java),
) { _, m, _ -> error(m.name) } as FontFamily.Resolver

private object NoHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: androidx.compose.ui.hapticfeedback.HapticFeedbackType) = Unit
}

/** Compose's owner of a window, internal to it. Composition only asks it for things it can answer with more stand-ins. */
private val NoOwner: Any = standIn(Class.forName("androidx.compose.ui.node.Owner"))

private fun standIn(type: Class<*>): Any = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, m, args ->
    when {
        m.name == "hashCode" -> System.identityHashCode(self)
        m.name == "equals" -> self === args[0]
        m.name == "toString" -> type.simpleName
        m.returnType == FontFamily.Resolver::class.java -> NoFonts
        m.returnType.isInterface -> standIn(m.returnType)
        else -> null
    }
}

@Suppress("UNCHECKED_CAST")
private val LocalOwner = Class.forName("androidx.compose.ui.platform.CompositionLocalsKt").getMethod("getLocalOwner").invoke(null) as ProvidableCompositionLocal<Any>

@Composable
private fun Locals(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalOwner provides NoOwner,
        LocalDensity provides Density(2.75f),
        LocalLayoutDirection provides LayoutDirection.Ltr,
        LocalFontFamilyResolver provides NoFonts,
        LocalHapticFeedback provides NoHaptics,
        content = content,
    )
}

private class Node(val ui: Any) {
    val children = ArrayList<Node>()

    /** LayoutNode is internal to Compose; a node without a window keeps its modifiers aside. */
    fun modifiers(): Int {
        val waiting = ui.javaClass.declaredFields.firstOrNull { it.name == "pendingModifier" } ?: return 0
        waiting.isAccessible = true
        return (waiting.get(ui) as? Modifier)?.foldIn(0) { n, _ -> n + 1 } ?: 0
    }
}

/** Compose's own nodes, kept in a tree of ours: they are never attached to a window. */
private class CountingApplier(root: Node) : AbstractApplier<Any>(root) {
    var made = 0
    private val known = java.util.IdentityHashMap<Any, Node>()

    private fun node(any: Any) = any as? Node ?: known.getOrPut(any) { Node(any) }

    override fun insertTopDown(index: Int, instance: Any) {
        made++
        node(current).children.add(index, node(instance))
    }

    override fun insertBottomUp(index: Int, instance: Any) = Unit

    override fun remove(index: Int, count: Int) {
        val list = node(current).children
        repeat(count) { list.removeAt(index) }
    }

    override fun move(from: Int, to: Int, count: Int) {
        val list = node(current).children
        val moved = List(count) { list.removeAt(from) }
        list.addAll(if (to > from) to - count else to, moved)
    }

    override fun onClear() = Unit

    fun all(n: Node): List<Node> = n.children.flatMap { listOf(it) + all(it) }
}
