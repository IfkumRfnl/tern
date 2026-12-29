package dev.terncode.design.page

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalWindowInfo

/** Pixels that the screen has; 0 when it has the window. */
val LocalPaneWidth = compositionLocalOf { 0 }

/** How wide the screen is that asks. */
@Composable
fun paneWidth(): Int = LocalPaneWidth.current.let { if (it > 0) it else LocalWindowInfo.current.containerSize.width }
