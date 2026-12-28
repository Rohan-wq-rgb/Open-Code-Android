package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.ToolActionStatus
import com.example.data.model.TurnBlock
import com.example.data.model.TurnUi
import com.example.ui.CommandApprovalChoice
import com.example.ui.WriteApprovalChoice
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcBg
import com.example.ui.theme.OcCodeInline
import com.example.ui.theme.OcDim
import com.example.ui.theme.OcError
import com.example.ui.theme.OcInk
import com.example.ui.theme.OcLine
import com.example.ui.theme.OcLink
import com.example.ui.theme.OcMuted
import com.example.ui.theme.OcOk
import com.example.ui.theme.OcSurface
import com.example.ui.theme.OcSurfaceDeep
import kotlinx.coroutines.delay

private val SPINNER_VERBS = listOf(
    "Pondering", "Cogitating", "Noodling", "Percolating",
    "Ruminating", "Musing", "Simmering", "Brewing",
    "Computing", "Herding", "Spelunking", "Cerebrating",
)
private val SPINNER_GLYPHS = listOf("·", "✢", "✳", "✶", "✻", "✽")

@Composable
fun TurnItem(
    turn: TurnUi,
    fontSizeSp: Float,
    onToggleThinking: (blockId: String) -> Unit,
    onResolveWriteApproval: (approvalId: String, choice: WriteApprovalChoice) -> Unit,
    onResolveCommandApproval: (approvalId: String, choice: CommandApprovalChoice) -> Unit,
) {
    val context = LocalContext.current
    var promptCopied by remember(turn.id) { mutableStateOf(false) }

    LaunchedEffect(promptCopied) {
        if (promptCopied) {
            delay(1500)
            promptCopied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
    ) {
        // User prompt pill with selection + copy button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(OcSurface)
                .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = OcMuted)) { append("> ") }
                        withStyle(SpanStyle(color = OcInk)) { append(turn.userPrompt) }
                    },
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 1.5f).sp,
                )
            }
            IconButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("prompt", turn.userPrompt))
                    promptCopied = true
                },
                modifier = Modifier.testTag("copy_prompt_button"),
            ) {
                Icon(
                    imageVector = if (promptCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_prompt),
                    tint = if (promptCopied) OcOk else OcMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        for (block in turn.blocks) {
            when (block) {
                is TurnBlock.ThinkingBlock -> {
                    ThinkingBlockView(
                        block = block,
                        fontSizeSp = fontSizeSp,
                        onToggle = { onToggleThinking(block.id) },
                    )
                }
                is TurnBlock.AssistantMarkdownBlock -> {
                    AssistantOutputView(
                        block = block,
                        fontSizeSp = fontSizeSp,
                    )
                }
                is TurnBlock.ToolActionBlock -> {
                    ToolActionLineView(
                        block = block,
                        fontSizeSp = fontSizeSp,
                    )
                }
                is TurnBlock.WriteApprovalBlock -> {
                    WriteApprovalCard(
                        block = block,
                        fontSizeSp = fontSizeSp,
                        onChoice = { choice -> onResolveWriteApproval(block.id, choice) },
                    )
                }
                is TurnBlock.CommandApprovalBlock -> {
                    CommandApprovalCard(
                        block = block,
                        fontSizeSp = fontSizeSp,
                        onChoice = { choice -> onResolveCommandApproval(block.id, choice) },
                    )
                }
                is TurnBlock.TodoListBlock -> {
                    TodoListCard(
                        block = block,
                        fontSizeSp = fontSizeSp,
                    )
                }
            }
        }

        if (turn.metaText.isNotEmpty()) {
            Text(
                text = turn.metaText,
                color = OcDim,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (fontSizeSp * 0.78f).sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun ThinkingBlockView(
    block: TurnBlock.ThinkingBlock,
    fontSizeSp: Float,
    onToggle: () -> Unit,
) {
    val wordCount = remember(block.text) {
        block.text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
    }
    val label = if (block.isStreaming) {
        "✻ Thinking… (streaming…)"
    } else {
        "✻ Thinking… ($wordCount words${if (block.expanded) "" else " — tap to expand"})"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Text(
            text = label,
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontStyle = FontStyle.Italic,
            fontSize = (fontSizeSp * 0.82f).sp,
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .clickable(onClick = onToggle)
                .padding(vertical = 4.dp, horizontal = 2.dp),
        )
        AnimatedVisibility(visible = block.expanded || block.isStreaming) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .drawBehind {
                        drawLine(
                            color = OcLine,
                            start = Offset(0f, 0f),
                            end = Offset(0f, size.height),
                            strokeWidth = 2.dp.toPx(),
                        )
                    }
                    .padding(start = 12.dp, top = 2.dp, bottom = 4.dp)
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = block.text,
                    color = OcMuted,
                    fontFamily = JetBrainsMonoFamily,
                    fontStyle = FontStyle.Italic,
                    fontSize = (fontSizeSp * 0.84f).sp,
                    lineHeight = (fontSizeSp * 1.45f).sp,
                )
            }
        }
    }
}

@Composable
private fun AssistantOutputView(
    block: TurnBlock.AssistantMarkdownBlock,
    fontSizeSp: Float,
) {
    val context = LocalContext.current
    var copied by remember(block.id) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (block.isStreaming && block.content.isEmpty()) {
            ClaudeSpinner(startedAtMs = block.startedAtMs, fontSizeSp = fontSizeSp)
        } else {
            Text(
                text = "●",
                color = OcInk,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (fontSizeSp * 0.9f).sp,
                modifier = Modifier.padding(top = 2.dp, end = 8.dp),
            )
            MarkdownText(
                source = block.content,
                fontSizeSp = fontSizeSp,
                modifier = Modifier.weight(1f),
            )
            if (!block.isStreaming && block.content.isNotBlank()) {
                IconButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("response", block.content))
                        copied = true
                    },
                    modifier = Modifier.testTag("copy_response_button"),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.cd_copy_response),
                        tint = if (copied) OcOk else OcDim,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ClaudeSpinner(
    startedAtMs: Long,
    fontSizeSp: Float,
) {
    var tick by remember { mutableIntStateOf(0) }
    var elapsedSec by remember { mutableLongStateOf(0L) }
    val baseVerbIdx = remember { (SPINNER_VERBS.indices).random() }

    LaunchedEffect(startedAtMs) {
        while (true) {
            tick++
            elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
            delay(140L)
        }
    }

    val glyph = SPINNER_GLYPHS[tick % SPINNER_GLYPHS.size]
    val verb = SPINNER_VERBS[(baseVerbIdx + (elapsedSec / 4L).toInt()) % SPINNER_VERBS.size]

    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = OcAccent, fontWeight = FontWeight.Bold)) { append("$glyph ") }
            withStyle(SpanStyle(color = OcAccent)) { append("$verb… ") }
            withStyle(SpanStyle(color = OcMuted)) { append("(${elapsedSec}s · tap stop to interrupt)") }
        },
        fontFamily = JetBrainsMonoFamily,
        fontSize = fontSizeSp.sp,
    )
}

@Composable
private fun ToolActionLineView(
    block: TurnBlock.ToolActionBlock,
    fontSizeSp: Float,
) {
    val dotColor = when (block.status) {
        ToolActionStatus.RUNNING -> OcMuted
        ToolActionStatus.DONE -> OcOk
        ToolActionStatus.FAILED -> OcError
    }
    val displayTitle = when {
        block.toolName == "list_files" -> "List"
        block.toolName == "read_file" -> "Read"
        block.toolName == "edit_file" -> "Edit"
        block.toolName == "write_file" -> "Write"
        block.toolName == "delete_file" -> "Delete"
        block.toolName == "move_file" -> "Move"
        block.toolName == "glob_files" -> "Glob"
        block.toolName == "grep_files" -> "Grep"
        block.toolName == "todo_write" -> "Todo"
        block.toolName == "compact" -> "Compact"
        block.toolName == "create_directory" -> "Mkdir"
        block.toolName == "run_command" -> "Bash"
        block.toolName == "fallback" -> "Fallback"
        block.toolName.startsWith("github_") ->
            "GitHub · " + block.toolName.removePrefix("github_").replace('_', ' ')
        else -> block.toolName
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "●",
            color = dotColor,
            fontFamily = JetBrainsMonoFamily,
            fontSize = (fontSizeSp * 0.9f).sp,
            modifier = Modifier.padding(top = 1.dp, end = 8.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            fontWeight = FontWeight.Bold,
                            color = if (block.status == ToolActionStatus.FAILED) OcError else OcInk,
                        )
                    ) {
                        append(displayTitle)
                    }
                    withStyle(SpanStyle(color = if (block.status == ToolActionStatus.FAILED) OcError else OcInk)) {
                        append("(${block.argsSummary})")
                    }
                },
                fontFamily = JetBrainsMonoFamily,
                fontSize = (fontSizeSp * 0.92f).sp,
            )
            if (block.resultSummary.isNotEmpty()) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = OcDim)) { append("⎿  ") }
                        withStyle(
                            SpanStyle(
                                color = if (block.status == ToolActionStatus.FAILED) OcError else OcMuted
                            )
                        ) {
                            append(block.resultSummary)
                        }
                    },
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = (fontSizeSp * 0.85f).sp,
                    lineHeight = (fontSizeSp * 1.35f).sp,
                )
            }
        }
    }
}

@Composable
private fun WriteApprovalCard(
    block: TurnBlock.WriteApprovalBlock,
    fontSizeSp: Float,
    onChoice: (WriteApprovalChoice) -> Unit,
) {
    var previewOpen by remember(block.id) { mutableStateOf(block.isEdit || block.isDelete || block.diffPreview.isNotBlank()) }
    val hasDiff = block.diffPreview.isNotBlank()
    val verb = when {
        block.isDelete -> "delete"
        block.isEdit -> "edit"
        block.exists -> "overwrite"
        else -> "create"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, top = 6.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(OcSurface)
            .border(1.dp, if (block.isDelete) OcError else OcAccent, RoundedCornerShape(8.dp))
            .padding(12.dp),
    ) {
        Text(
            text = buildAnnotatedString {
                append("Do you want to $verb ")
                withStyle(SpanStyle(color = OcCodeInline, fontWeight = FontWeight.Bold)) { append(block.path) }
                append("? ")
                withStyle(SpanStyle(color = OcMuted)) { append("(${block.totalLines} lines)") }
            },
            color = OcInk,
            fontFamily = JetBrainsMonoFamily,
            fontSize = (fontSizeSp * 0.86f).sp,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (previewOpen) {
                if (hasDiff) "▼ Hide diff" else "▼ Hide preview"
            } else {
                if (hasDiff) "▶ Show diff" else "▶ Preview file content"
            },
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = (fontSizeSp * 0.8f).sp,
            modifier = Modifier
                .clickable { previewOpen = !previewOpen }
                .padding(vertical = 4.dp),
        )
        AnimatedVisibility(visible = previewOpen) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(OcSurfaceDeep)
                    .border(1.dp, OcLine, RoundedCornerShape(6.dp))
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(8.dp),
            ) {
                if (hasDiff) {
                    val annotatedDiff = remember(block.diffPreview) {
                        buildAnnotatedString {
                            val lines = block.diffPreview.split("\n")
                            lines.forEachIndexed { idx, line ->
                                val style = when {
                                    line.startsWith("+++") || line.startsWith("---") -> SpanStyle(color = OcMuted, fontWeight = FontWeight.Bold)
                                    line.startsWith("@@") -> SpanStyle(color = OcLink)
                                    line.startsWith("+") -> SpanStyle(color = OcOk)
                                    line.startsWith("-") -> SpanStyle(color = OcError)
                                    else -> SpanStyle(color = OcInk)
                                }
                                withStyle(style) { append(line) }
                                if (idx + 1 < lines.size) append("\n")
                            }
                        }
                    }
                    Text(
                        text = annotatedDiff,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = (fontSizeSp * 0.8f).sp,
                    )
                } else {
                    Text(
                        text = block.previewContent,
                        color = OcInk,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = (fontSizeSp * 0.8f).sp,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onChoice(WriteApprovalChoice.YES) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (block.isDelete) OcError else OcAccent,
                    contentColor = OcBg,
                ),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("write_approve_yes"),
            ) {
                Text("Yes", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            if (!block.isDelete) {
                OutlinedButton(
                    onClick = { onChoice(WriteApprovalChoice.ALLOW_SESSION_EDITS) },
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.testTag("allow_edits_button"),
                ) {
                    Text("Allow edits", color = OcOk, fontFamily = JetBrainsMonoFamily)
                }
            }
            OutlinedButton(
                onClick = { onChoice(WriteApprovalChoice.NO) },
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("write_approve_no"),
            ) {
                Text("No", color = OcInk, fontFamily = JetBrainsMonoFamily)
            }
        }
    }
}

@Composable
private fun TodoListCard(
    block: TurnBlock.TodoListBlock,
    fontSizeSp: Float,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, top = 4.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(OcSurface)
            .border(1.dp, OcLine, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val done = block.items.count { it.status == "completed" }
        Text(
            text = "Task Checklist ($done/${block.items.size})",
            color = OcAccent,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.Bold,
            fontSize = (fontSizeSp * 0.82f).sp,
        )
        block.items.forEach { todo ->
            val (glyph, color) = when (todo.status) {
                "completed" -> "☑" to OcOk
                "in_progress" -> "◐" to OcAccent
                else -> "☐" to OcMuted
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = glyph,
                    color = color,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = (fontSizeSp * 0.85f).sp,
                )
                Text(
                    text = todo.content,
                    color = if (todo.status == "completed") OcDim else OcInk,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = (fontSizeSp * 0.85f).sp,
                    textDecoration = if (todo.status == "completed") TextDecoration.LineThrough else TextDecoration.None,
                )
            }
        }
    }
}

@Composable
private fun CommandApprovalCard(
    block: TurnBlock.CommandApprovalBlock,
    fontSizeSp: Float,
    onChoice: (CommandApprovalChoice) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, top = 6.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(OcSurface)
            .border(1.dp, OcAccent, RoundedCornerShape(8.dp))
            .padding(12.dp),
    ) {
        Text(
            text = buildAnnotatedString {
                append("Run command on agent ")
                withStyle(SpanStyle(color = OcCodeInline, fontWeight = FontWeight.Bold)) {
                    append(block.targetLabel)
                }
                append("?")
            },
            color = OcInk,
            fontFamily = JetBrainsMonoFamily,
            fontSize = (fontSizeSp * 0.86f).sp,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(OcSurfaceDeep)
                .border(1.dp, OcLine, RoundedCornerShape(6.dp))
                .padding(8.dp),
        ) {
            Text(
                text = block.command,
                color = OcInk,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (fontSizeSp * 0.82f).sp,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = { onChoice(CommandApprovalChoice.YES) },
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("Yes", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { onChoice(CommandApprovalChoice.ALWAYS_THIS_SESSION) },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("Always", color = OcInk, fontFamily = JetBrainsMonoFamily)
            }
            OutlinedButton(
                onClick = { onChoice(CommandApprovalChoice.NO) },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("No", color = OcInk, fontFamily = JetBrainsMonoFamily)
            }
        }
    }
}
