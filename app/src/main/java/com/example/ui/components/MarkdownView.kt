package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcCodeBg
import com.example.ui.theme.OcCodeInline
import com.example.ui.theme.OcDim
import com.example.ui.theme.OcInk
import com.example.ui.theme.OcLine
import com.example.ui.theme.OcLink
import com.example.ui.theme.OcMuted
import com.example.ui.theme.OcOk
import com.example.ui.theme.OcSurfaceDeep
import kotlinx.coroutines.delay

private sealed class MdBlock {
    data class Paragraph(val text: String) : MdBlock()
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class BulletItem(val text: String) : MdBlock()
    data class NumberItem(val number: String, val text: String) : MdBlock()
    data class CodeBlock(val lang: String, val code: String) : MdBlock()
}

@Composable
fun MarkdownText(
    source: String,
    fontSizeSp: Float,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(source) { parseMarkdownBlocks(source) }
    val baseStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        color = OcInk,
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp * 1.55f).sp,
    )

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Heading -> {
                    val scale = when (block.level) {
                        1 -> 1.18f
                        2 -> 1.1f
                        else -> 1.0f
                    }
                    InlineMarkdownText(
                        text = block.text,
                        style = baseStyle.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = (fontSizeSp * scale).sp,
                        ),
                    )
                }
                is MdBlock.Paragraph -> {
                    InlineMarkdownText(text = block.text, style = baseStyle)
                }
                is MdBlock.BulletItem -> {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "• ",
                            style = baseStyle.copy(color = OcAccent),
                            modifier = Modifier.padding(start = 6.dp, end = 4.dp),
                        )
                        InlineMarkdownText(
                            text = block.text,
                            style = baseStyle,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MdBlock.NumberItem -> {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "${block.number}. ",
                            style = baseStyle.copy(color = OcMuted),
                            modifier = Modifier.padding(start = 4.dp, end = 4.dp),
                        )
                        InlineMarkdownText(
                            text = block.text,
                            style = baseStyle,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MdBlock.CodeBlock -> {
                    CodeBlockCard(
                        lang = block.lang,
                        code = block.code,
                        fontSizeSp = (fontSizeSp * 0.88f).coerceAtLeast(11f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(
    lang: String,
    code: String,
    fontSizeSp: Float,
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(OcSurfaceDeep)
            .border(1.dp, OcLine, RoundedCornerShape(6.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(OcCodeBg.copy(alpha = 0.55f))
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = lang.ifBlank { "code" },
                color = OcDim,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (fontSizeSp * 0.85f).sp,
            )
            IconButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("code", code))
                    copied = true
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_code),
                    tint = if (copied) OcOk else OcMuted,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            SelectionContainer {
                Text(
                    text = code,
                    color = OcInk,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 1.45f).sp,
                )
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun InlineMarkdownText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val annotated = remember(text) { parseInlineMarkdown(text) }
    ClickableText(
        text = annotated,
        style = style,
        modifier = modifier,
        onClick = { offset ->
            annotated.getStringAnnotations(tag = "URL", start = offset, end = offset)
                .firstOrNull()?.let { ann ->
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ann.item)))
                    } catch (_: Exception) {
                    }
                }
        },
    )
}

private fun parseMarkdownBlocks(src: String): List<MdBlock> {
    val lines = src.split("\n")
    val out = mutableListOf<MdBlock>()
    val para = mutableListOf<String>()
    var inCode = false
    var codeLang = ""
    val codeLines = mutableListOf<String>()

    fun flushPara() {
        if (para.isNotEmpty()) {
            out.add(MdBlock.Paragraph(para.joinToString("\n")))
            para.clear()
        }
    }

    for (line in lines) {
        val trimmed = line.trimStart()
        if (inCode) {
            if (trimmed.startsWith("```")) {
                out.add(MdBlock.CodeBlock(codeLang, codeLines.joinToString("\n")))
                codeLines.clear()
                codeLang = ""
                inCode = false
            } else {
                codeLines.add(line)
            }
            continue
        }
        if (trimmed.startsWith("```")) {
            flushPara()
            inCode = true
            codeLang = trimmed.removePrefix("```").trim()
            continue
        }
        val headingMatch = Regex("^(#{1,4})\\s+(.*)").matchEntire(line)
        if (headingMatch != null) {
            flushPara()
            out.add(MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2]))
            continue
        }
        val bulletMatch = Regex("^\\s*[-*•]\\s+(.*)").matchEntire(line)
        if (bulletMatch != null) {
            flushPara()
            out.add(MdBlock.BulletItem(bulletMatch.groupValues[1]))
            continue
        }
        val numMatch = Regex("^\\s*(\\d+)[.)]\\s+(.*)").matchEntire(line)
        if (numMatch != null) {
            flushPara()
            out.add(MdBlock.NumberItem(numMatch.groupValues[1], numMatch.groupValues[2]))
            continue
        }
        if (line.isBlank()) {
            flushPara()
        } else {
            para.add(line)
        }
    }
    if (inCode) {
        out.add(MdBlock.CodeBlock(codeLang, codeLines.joinToString("\n")))
    }
    flushPara()
    return out
}

private fun parseInlineMarkdown(input: String): AnnotatedString {
    val tokenRegex = Regex(
        """`([^`\n]+)`|\*\*([^*\n]+)\*\*|(?<!\w)\*([^*\n]+)\*(?!\w)|\[([^\]\n]+)\]\((https?://[^)\s]+)\)"""
    )
    return buildAnnotatedString {
        var idx = 0
        for (match in tokenRegex.findAll(input)) {
            if (match.range.first > idx) {
                append(input.substring(idx, match.range.first))
            }
            val code = match.groups[1]?.value
            val bold = match.groups[2]?.value
            val italic = match.groups[3]?.value
            val linkLabel = match.groups[4]?.value
            val linkUrl = match.groups[5]?.value

            when {
                code != null -> {
                    withStyle(
                        SpanStyle(
                            background = OcCodeBg,
                            color = OcCodeInline,
                            fontFamily = JetBrainsMonoFamily,
                        )
                    ) {
                        append(" $code ")
                    }
                }
                bold != null -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = OcInk)) {
                        append(bold)
                    }
                }
                italic != null -> {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = OcInk)) {
                        append(italic)
                    }
                }
                linkLabel != null && linkUrl != null -> {
                    pushStringAnnotation(tag = "URL", annotation = linkUrl)
                    withStyle(SpanStyle(color = OcLink, textDecoration = TextDecoration.Underline)) {
                        append(linkLabel)
                    }
                    pop()
                }
            }
            idx = match.range.last + 1
        }
        if (idx < input.length) {
            append(input.substring(idx))
        }
    }
}
