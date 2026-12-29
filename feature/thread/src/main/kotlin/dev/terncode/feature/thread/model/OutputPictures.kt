package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.ViewedImages

/*
 * Ported from T3 Code at 2fe9f932 (MIT, see NOTICE): `turnItemOutputImages` in
 * packages/client-runtime/src/work-log/itemDetail.ts, with `toolOutputImages` of packages/shared/src/toolOutput.ts.
 */

/**
 * The pictures a tool answered with, up to eight, each fetched by its place in the answer (`tool-output-image`): the
 * machine no longer sends their bytes. None for a picture the tool opened, which comes by its path instead.
 */
internal fun outputPictures(item: TurnItem): List<AttachmentMark> {
    if (item !is DynamicToolItem || item.outputOmitted || ViewedImages.of(item) != null) return emptyList()
    val raw = item.output?.text?.takeIf { it.length <= LONGEST_OUTPUT } ?: return emptyList()
    val output = ToolDetail.parse(raw) ?: return emptyList()
    return List(ToolDetail.imageBlocks(output).size) { PictureMarks.output(item.threadId, item.id, it) }
}

/** What an open tool shows, with the pictures it answered with; pictures alone have no words beside them, as in T3. */
internal fun withOutputPictures(content: StepContent?, item: TurnItem): StepContent? {
    val pictures = outputPictures(item)
    if (pictures.isEmpty()) return content
    return when (content) {
        null -> StepContent.Output("", pictures)
        is StepContent.Output -> content.copy(pictures = pictures)
        else -> content
    }
}

private const val LONGEST_OUTPUT = 4 shl 20
