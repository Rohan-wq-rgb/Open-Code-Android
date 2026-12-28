package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.PermissionMode
import com.example.data.model.TodoItem
import com.example.domain.SlashCommandSpec
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcBg
import com.example.ui.theme.OcDim
import com.example.ui.theme.OcInk
import com.example.ui.theme.OcLine
import com.example.ui.theme.OcLink
import com.example.ui.theme.OcMuted
import com.example.ui.theme.OcOk
import com.example.ui.theme.OcSurface
import com.example.ui.theme.OcWarn

@Composable
fun SlashCommandMenu(
    commands: List<SlashCommandSpec>,
    onSelect: (SlashCommandSpec) -> Unit,
) {
    if (commands.isEmpty()) return
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = OcSurface,
        border = BorderStroke(1.dp, OcLine),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .testTag("slash_command_menu"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
        ) {
            commands.forEach { spec ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(spec) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = spec.command,
                        color = OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                    )
                    if (spec.argsHint.isNotEmpty()) {
                        Text(
                            text = spec.argsHint,
                            color = OcDim,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = spec.description,
                        color = OcMuted,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun FileMentionMenu(
    files: List<String>,
    query: String,
    onSelect: (String) -> Unit,
) {
    val filtered = remember(files, query) {
        if (query.isEmpty()) files.take(8)
        else files.filter { it.contains(query, ignoreCase = true) }.take(8)
    }
    if (filtered.isEmpty()) return

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = OcSurface,
        border = BorderStroke(1.dp, OcLine),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .testTag("file_mention_menu"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 200.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
        ) {
            Text(
                text = "ATTACH FILE CONTEXT (@)",
                color = OcDim,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 10.sp,
                letterSpacing = 1.2.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
            filtered.forEach { path ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(path) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "@$path",
                        color = OcLink,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun LiveTodoBanner(todos: List<TodoItem>) {
    if (todos.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val done = todos.count { it.status == "completed" }
    val activeTask = todos.firstOrNull { it.status == "in_progress" } ?: todos.firstOrNull { it.status == "pending" }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = OcSurface,
        border = BorderStroke(1.dp, OcLine),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .testTag("live_todo_banner"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (expanded) "▾" else "▸",
                    color = OcMuted,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 11.sp,
                )
                Text(
                    text = "Tasks $done/${todos.size}",
                    color = if (done == todos.size) OcOk else OcAccent,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                )
                if (activeTask != null) {
                    Text(
                        text = "· ${activeTask.content}",
                        color = OcInk,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(
                        text = "· All tasks complete",
                        color = OcOk,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(OcBg)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    todos.forEach { todo ->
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
                                fontSize = 12.sp,
                            )
                            Text(
                                text = todo.content,
                                color = if (todo.status == "completed") OcDim else OcInk,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 12.sp,
                                textDecoration = if (todo.status == "completed") TextDecoration.LineThrough else TextDecoration.None,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModePill(
    mode: PermissionMode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cdMode = stringResource(R.string.cd_cycle_permission_mode)
    val (tint, prefix) = when (mode) {
        PermissionMode.DEFAULT -> OcMuted to "▸▸"
        PermissionMode.ACCEPT_EDITS -> OcOk to "▸▸"
        PermissionMode.PLAN -> OcWarn to "⏸"
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = OcBg,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.55f)),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .semantics { contentDescription = cdMode },
    ) {
        Text(
            text = "$prefix ${mode.label}",
            color = tint,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}
