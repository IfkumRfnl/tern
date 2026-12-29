package dev.terncode.feature.pulls

/** A thread the machine links to the pull request. */
data class LinkedThread(val id: String, val title: String, val settled: Boolean, val archived: Boolean = false)

data class StackLayer(val number: Int, val title: String, val state: PullState, val here: Boolean)

/** A comment that was written and not sent yet. [from] is the first line of a stretch. [path] keeps it when the lines are read anew. */
data class LineDraft(val file: Int, val line: Int, val from: Int?, val body: String, val path: String = "")
