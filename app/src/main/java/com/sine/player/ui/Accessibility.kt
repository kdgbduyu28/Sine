package com.sine.player.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics

private val moves = setOf(
    FocusDirection.Up, FocusDirection.Down, FocusDirection.Left, FocusDirection.Right, FocusDirection.Next, FocusDirection.Previous,
)

/**
 * For dialogs drawn over a page: the arrow keys can't wander off to what's behind, and TalkBack
 * reads [title] when it opens. Focus still moves when code asks for it.
 */
fun Modifier.dialogFocus(title: String): Modifier = this
    .semantics { paneTitle = title }
    .focusProperties { onExit = { if (requestedFocusDirection in moves) cancelFocusChange() } }
    .focusGroup()

/** Text that comes and goes by itself is read out by TalkBack when it appears or changes. */
fun Modifier.announced(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

/** Whether a screen reader is on; controls then shouldn't hide while being read. */
fun Context.screenReaderOn(): Boolean =
    getSystemService(AccessibilityManager::class.java)
        ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN)
        ?.isNotEmpty() == true
