package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import io.github.brealorg.subshell.ui.InboxSwipeAction
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.components.SwipeActionSurface
import io.github.brealorg.subshell.ui.components.SwipeActionVisual

/** What one side of an Inbox row does when swiped: its label, icon and what runs. */
internal data class InboxSwipeChoice(
    val label: UiText,
    val icon: ImageVector,
    val run: () -> Unit,
)

/** The choice the reader's [action] names on a row offering [read] and [setAside]. */
internal fun inboxSwipeChoiceFor(
    action: InboxSwipeAction,
    read: InboxSwipeChoice?,
    setAside: InboxSwipeChoice?,
): InboxSwipeChoice? = when (action) {
    InboxSwipeAction.NONE -> null
    InboxSwipeAction.READ -> read
    InboxSwipeAction.SET_ASIDE -> setAside
}

/**
 * INBOXSWIPE01_AN_INBOX_ROW_IS_SWIPED_AS_A_POST_IS_V1 (owner 2026-12-16: "swipe-featuren ifra
 * hovedfeeden for behandling av ting i inbox"): the feed's swipe surface, distance, haptic and
 * master switch, with the reader's Inbox choices (Settings › Swipe actions › Inbox). [read] marks
 * the row read or unread, [setAside] dismisses or archives it; a row passes null for what it does
 * not offer, and that side is not dragged. TalkBack gets both as actions on the row.
 */
@Composable
internal fun InboxSwipeSurface(
    state: SubshellState,
    read: InboxSwipeChoice?,
    setAside: InboxSwipeChoice?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable (Modifier) -> Unit,
) {
    val left = inboxSwipeChoiceFor(state.inboxSwipeLeftAction, read, setAside)
    val right = inboxSwipeChoiceFor(state.inboxSwipeRightAction, read, setAside)
    val readColours = MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    val asideColours = MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    fun visual(choice: InboxSwipeChoice?): SwipeActionVisual? = choice?.let {
        val (container, onContainer) = if (choice === read) readColours else asideColours
        SwipeActionVisual(
            label = choice.label,
            icon = choice.icon,
            containerColor = container,
            contentColor = onContainer,
            enabled = true,
        )
    }
    val actionLabels = listOfNotNull(read, setAside).map { choice -> choice to choice.label.asString() }
    SwipeActionSurface(
        modifier = modifier.fillMaxWidth(),
        enabled = state.swipeActionsEnabled && enabled,
        reduceMotion = state.motionReduced,
        shape = MaterialTheme.shapes.large,
        leftAction = visual(left),
        rightAction = visual(right),
        onLeft = { left?.run?.invoke() },
        onRight = { right?.run?.invoke() },
    ) { swipeModifier ->
        content(
            swipeModifier.semantics {
                if (enabled && actionLabels.isNotEmpty()) {
                    customActions = actionLabels.map { (choice, label) ->
                        CustomAccessibilityAction(label) {
                            choice.run()
                            true
                        }
                    }
                }
            },
        )
    }
}
