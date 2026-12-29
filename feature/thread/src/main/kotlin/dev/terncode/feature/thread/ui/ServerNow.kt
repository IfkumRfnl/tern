package dev.terncode.feature.thread.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * How far the machine's clock runs ahead of the phone's, in ms (ServerClock): a live timer counts from a time the machine
 * stamped, so "now" is the machine's (T3 Code packages/client-runtime/src/clock.ts, toServerClock, at 678a906e).
 */
val LocalClockAhead = staticCompositionLocalOf { 0L }
