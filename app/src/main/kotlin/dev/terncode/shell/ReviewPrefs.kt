package dev.terncode.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import dev.terncode.feature.pulls.MergeMethods
import dev.terncode.feature.review.FileFilter

/**
 * What the reviews of threads and pull requests remember, as T3 keeps it in its mobile preferences
 * (`pullRequestHideTestFiles`, `pullRequestHideViewedFiles`, and the appearance's `codeWordBreak`, off at first): one
 * choice for both.
 */
internal object ReviewPrefs {
    private const val FILE = "review"
    private const val TESTS = "hideTests"
    private const val VIEWED = "hideViewed"
    private const val WRAP = "codeWordBreak"
    private const val MERGE = "mergeMethod"
    private const val KIND = "workflowQuestionKind"

    /** As it was last left. */
    fun filter(context: Context): FileFilter {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return filter({ prefs.getBoolean(it, false) }) { changes ->
            val edit = prefs.edit()
            for ((key, on) in changes) edit.putBoolean(key, on)
            edit.apply()
        }
    }

    /** The word wrap alone, for the file viewer (T3 `ThreadFilesRouteScreen`: the same `codeWordBreak`). */
    fun wrap(context: Context): Boolean = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(WRAP, false)

    fun keepWrap(context: Context, on: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(WRAP, on).apply()

    /** The method pull requests were last merged with (T3 `preferences.pullRequestMergeMethod`), over restarts. */
    fun rememberMerge(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (MergeMethods.last == null) MergeMethods.last = prefs.getString(MERGE, null)
        MergeMethods.keep = { prefs.edit().putString(MERGE, it).apply() }
    }

    /** The kind of question the workflows' Needs you is narrowed to (T3 `workflowQuestionKind`). */
    fun questionKind(context: Context): String? = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KIND, null)

    fun keepQuestionKind(context: Context, kind: String?) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KIND, kind).apply()

    /** Over any store: [read] a choice, [write] changed ones. */
    fun filter(read: (String) -> Boolean, write: (Map<String, Boolean>) -> Unit): FileFilter = FileFilter(
        read(TESTS), read(VIEWED),
        keep = { tests, viewed -> write(mapOf(TESTS to tests, VIEWED to viewed)) },
        wrap = read(WRAP),
        keepWrap = { write(mapOf(WRAP to it)) },
    )
}

/** Android says so itself from 13 on. */
internal fun Context.copyText(text: String, said: (String) -> Unit) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) said("Copied")
}
