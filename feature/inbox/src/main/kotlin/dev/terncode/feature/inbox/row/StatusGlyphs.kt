// Which status has which sign follows T3 Code apps/mobile/src/features/threads/thread-list-items.tsx
// (STATUS_LABEL_BY_STATUS, wokeStatus) at bd8b92385. MIT, see NOTICE. The shapes are Tern's own.
package dev.terncode.feature.inbox.row

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.feature.inbox.model.RowStatusKind

/** T3's filled status signs, each one path on a grid of 24 with its mark cut out, so it stands on any ground. Main thread. */
internal object StatusGlyphs {
    private val shield by lazy(LazyThreadSafetyMode.NONE) {
        val p = Path()
        p.moveTo(12f, 1.5f)
        p.cubicTo(14.6f, 3.6f, 17.6f, 4.7f, 21f, 4.9f)
        p.lineTo(21f, 11.5f)
        p.cubicTo(21f, 17f, 17.4f, 20.8f, 12f, 22.8f)
        p.cubicTo(6.6f, 20.8f, 3f, 17f, 3f, 11.5f)
        p.lineTo(3f, 4.9f)
        p.cubicTo(6.4f, 4.7f, 9.4f, 3.6f, 12f, 1.5f)
        p.close()
        cut(p, exclamation())
    }
    private val warning by lazy(LazyThreadSafetyMode.NONE) { cut(disc(), exclamation()) }
    private val question by lazy(LazyThreadSafetyMode.NONE) { cut(disc(), letter("?")) }
    private val check by lazy(LazyThreadSafetyMode.NONE) {
        cut(disc(), stroked(2.6f) { moveTo(7.2f, 12.4f); lineTo(10.6f, 15.8f); lineTo(16.9f, 8.9f) })
    }
    private val person by lazy(LazyThreadSafetyMode.NONE) {
        Path().apply {
            addCircle(12f, 7.2f, 5f, Path.Direction.CW)
            moveTo(2.8f, 22f)
            cubicTo(2.8f, 16.6f, 6.6f, 14f, 12f, 14f)
            cubicTo(17.4f, 14f, 21.2f, 16.6f, 21.2f, 22f)
            close()
        }.asComposePath()
    }
    private val alarm by lazy(LazyThreadSafetyMode.NONE) {
        val face = Path().apply { addCircle(12f, 13.2f, 8.8f, Path.Direction.CW) }
        val whole = cutPath(face, stroked(2.2f) { moveTo(12f, 8.4f); lineTo(12f, 13.4f); lineTo(15.2f, 15.4f) })
        whole.op(stroked(2.6f) { moveTo(2.6f, 6.4f); lineTo(6.4f, 2.8f); moveTo(21.4f, 6.4f); lineTo(17.6f, 2.8f) }, Path.Op.UNION)
        whole.asComposePath()
    }

    /** [size] in pixels; [ring] for the dashed circles of work in hand. */
    fun draw(scope: DrawScope, kind: RowStatusKind, at: Offset, size: Float, color: Color, ring: Stroke) {
        val path = when (kind) {
            RowStatusKind.Working, RowStatusKind.Goal, RowStatusKind.SettingUp, RowStatusKind.Waiting -> return dashes(scope, kind == RowStatusKind.Waiting, at, size, color, ring)
            RowStatusKind.Connecting, RowStatusKind.Reconnecting, RowStatusKind.Offline -> return scope.drawIcon(Icons.Cloud, color, at, 13.dp)
            RowStatusKind.Approval -> shield
            RowStatusKind.Input -> question
            RowStatusKind.NeedsYou, RowStatusKind.Request -> person
            RowStatusKind.Failed, RowStatusKind.Limited -> warning
            RowStatusKind.Done -> check
            RowStatusKind.Woke -> alarm
        }
        scope.withTransform({
            translate(at.x, at.y)
            scale(size / GRID, size / GRID, Offset.Zero)
        }) { drawPath(path, color) }
    }

    /** `circle.dashed`, and `circle.dashed.inset.filled` for Waiting. */
    private fun dashes(scope: DrawScope, filled: Boolean, at: Offset, size: Float, color: Color, ring: Stroke) {
        val r = size / 2 - ring.width / 2
        val c = Offset(at.x + size / 2, at.y + size / 2)
        for (i in 0 until DASHES) scope.drawArc(color, i * (360f / DASHES) - 90f, 360f / DASHES / 2f, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = ring)
        if (filled) scope.drawCircle(color, size * 0.22f, c)
    }

    private fun disc() = Path().apply { addCircle(12f, 12f, 11f, Path.Direction.CW) }

    private fun exclamation() = Path().apply {
        addRoundRect(RectF(10.7f, 6.2f, 13.3f, 13.6f), 1.3f, 1.3f, Path.Direction.CW)
        addCircle(12f, 16.9f, 1.6f, Path.Direction.CW)
    }

    private fun letter(text: String): Path {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f; typeface = Typeface.DEFAULT_BOLD }
        val out = Path()
        paint.getTextPath(text, 0, text.length, 0f, 0f, out)
        val b = RectF()
        out.computeBounds(b, true)
        out.offset(12f - b.centerX(), 12f - b.centerY())
        return out
    }

    private fun stroked(width: Float, draw: Path.() -> Unit): Path {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        return Path().also { pen.getFillPath(Path().apply(draw), it) }
    }

    private fun cutPath(from: Path, mark: Path) = Path().also { it.op(from, mark, Path.Op.DIFFERENCE) }

    private fun cut(from: Path, mark: Path) = cutPath(from, mark).asComposePath()

    private const val GRID = 24f
    private const val DASHES = 8
}
