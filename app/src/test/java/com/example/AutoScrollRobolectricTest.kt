package com.example

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import com.example.data.model.ToolActionStatus
import com.example.data.model.TurnBlock
import com.example.data.model.TurnUi
import com.example.ui.components.TurnItem
import com.example.ui.components.bottomScrollAnchor
import com.example.ui.components.rememberFollowBottomConnection
import com.example.ui.theme.OpenCodeTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoScrollRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `followBottom continuously reveals 25 consecutive agent updates without jumping back to prompt`() {
        val turns = mutableStateListOf(
            TurnUi(
                id = "turn-1",
                userPrompt = "ORIGINAL_PROMPT_MARKER: Build the full Android app and run 25 steps.",
                blocks = emptyList(),
            )
        )
        lateinit var listState: LazyListState

        composeTestRule.setContent {
            OpenCodeTheme {
                listState = rememberLazyListState()
                val followBottom = rememberFollowBottomConnection(
                    listState = listState,
                    resetKey = turns.lastOrNull()?.id,
                    active = turns.isNotEmpty(),
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .nestedScroll(followBottom)
                        .testTag("chat_feed"),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    items(turns, key = { it.id }) { turn ->
                        TurnItem(
                            turn = turn,
                            fontSizeSp = 13f,
                            onToggleThinking = {},
                            onResolveWriteApproval = { _, _ -> },
                            onResolveCommandApproval = { _, _ -> },
                        )
                    }
                    bottomScrollAnchor()
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("ORIGINAL_PROMPT_MARKER", substring = true).assertIsDisplayed()

        var maxScrollOffset = 0
        // Simulate 25 consecutive agent updates (tool calls, terminal logs, file edits, streaming text)
        for (i in 1..25) {
            val current = turns[0]
            val newBlock = when {
                i % 3 == 0 -> TurnBlock.AssistantMarkdownBlock(
                    id = "blk-$i",
                    content = "Agent streaming update #$i: compiled module, wrote config, and updated logs.\nLine B for update #$i.",
                    isStreaming = i < 25,
                )
                else -> TurnBlock.ToolActionBlock(
                    id = "blk-$i",
                    toolName = if (i % 2 == 0) "run_terminal" else "write_file",
                    argsSummary = "step-$i/module_$i.kt",
                    resultSummary = "OK: completed agent update #$i",
                    status = if (i == 25) ToolActionStatus.DONE else ToolActionStatus.RUNNING,
                )
            }
            composeTestRule.runOnIdle {
                turns[0] = current.copy(blocks = current.blocks + newBlock)
            }
            composeTestRule.mainClock.advanceTimeBy(250L)
            composeTestRule.waitForIdle()

            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset > 0) {
                assertTrue(
                    "Scroll unexpectedly jumped backward at update #$i: was $maxScrollOffset, now ${listState.firstVisibleItemScrollOffset}",
                    listState.firstVisibleItemScrollOffset >= maxScrollOffset,
                )
                maxScrollOffset = listState.firstVisibleItemScrollOffset
            }
        }

        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()

        // The latest update must be visible at the bottom, and the original prompt must NOT be pulled back into view.
        assertFalse("Expected feed to be scrolled to the bottom after 25 updates", listState.canScrollForward)
        assertTrue("Expected scroll offset > 0 inside the long turn", listState.firstVisibleItemScrollOffset > 0 || listState.firstVisibleItemIndex > 0)
        composeTestRule.onNodeWithText("update #25", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("ORIGINAL_PROMPT_MARKER", substring = true).assertIsNotDisplayed()

        // Manual scroll upward should pause auto-follow so the user isn't yanked away.
        composeTestRule.onNodeWithTag("chat_feed").performTouchInput { swipeDown() }
        composeTestRule.mainClock.advanceTimeBy(300L)
        composeTestRule.waitForIdle()
        val offsetAfterUserScrollUp = listState.firstVisibleItemScrollOffset

        composeTestRule.runOnIdle {
            val current = turns[0]
            turns[0] = current.copy(
                blocks = current.blocks + TurnBlock.AssistantMarkdownBlock(
                    id = "blk-26",
                    content = "Agent streaming update #26 while user reads earlier output.",
                    isStreaming = false,
                )
            )
        }
        composeTestRule.mainClock.advanceTimeBy(300L)
        composeTestRule.waitForIdle()
        assertTrue(
            "Expected manual upward scroll to pause auto-follow",
            listState.firstVisibleItemScrollOffset <= offsetAfterUserScrollUp + 2,
        )

        // Submitting a new prompt (turn-2) must re-enable auto-follow and scroll to the newest bottom.
        composeTestRule.runOnIdle {
            turns.add(
                TurnUi(
                    id = "turn-2",
                    userPrompt = "FOLLOWUP_PROMPT_MARKER",
                    blocks = listOf(
                        TurnBlock.AssistantMarkdownBlock(
                            id = "blk-final",
                            content = "Final reply in turn 2.",
                            isStreaming = false,
                        )
                    ),
                )
            )
        }
        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
        assertFalse("Expected new prompt to re-enable auto-follow and scroll to bottom", listState.canScrollForward)
        composeTestRule.onNodeWithText("Final reply in turn 2.").assertIsDisplayed()
    }
}
