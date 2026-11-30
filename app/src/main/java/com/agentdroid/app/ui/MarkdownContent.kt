package com.agentdroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface MdBlock {
    data class TextBlock(val lines: List<String>) : MdBlock
    data class CodeBlock(val lang: String, val code: String) : MdBlock
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val lines = raw.lines()
    var i = 0
    val textBuf = mutableListOf<String>()

    fun flushText() {
        if (textBuf.isNotEmpty()) {
            blocks.add(MdBlock.TextBlock(textBuf.toList()))
            textBuf.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        if (line.trimStart().startsWith("```")) {
            flushText()
            val lang = line.trimStart().removePrefix("```").trim().ifEmpty { "text" }
            val codeBuf = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(lines[i])
                i++
            }
            blocks.add(MdBlock.CodeBlock(lang, codeBuf.toString()))
            if (i < lines.size) i++
        } else {
            textBuf.add(line)
            i++
        }
    }
    flushText()
    return blocks
}

private fun buildInlineMarkdown(line: String): AnnotatedString = buildAnnotatedString {
    var idx = 0
    while (idx < line.length) {
        if (line.startsWith("**", idx)) {
            val end = line.indexOf("**", idx + 2)
            if (end != -1) {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = ObsidianColors.TextPrimary))
                append(line.substring(idx + 2, end))
                pop()
                idx = end + 2
                continue
            }
        }
        if (line[idx] == '`') {
            val end = line.indexOf('`', idx + 1)
            if (end != -1) {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        color = ObsidianColors.Cyan,
                        background = ObsidianColors.SurfaceElevated,
                        fontSize = 12.sp
                    )
                )
                append(" ")
                append(line.substring(idx + 1, end))
                append(" ")
                pop()
                idx = end + 1
                continue
            }
        }
        append(line[idx])
        idx++
    }
}

@Composable
fun DiffOrCodeLines(
    code: String,
    isDiff: Boolean,
    modifier: Modifier = Modifier
) {
    val lines = code.lines()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp)
    ) {
        for (line in lines) {
            val isAdd = isDiff && line.startsWith("+") && !line.startsWith("+++")
            val isDel = isDiff && line.startsWith("-") && !line.startsWith("---")
            val isHunk = isDiff && line.startsWith("@@")
            val bg = when {
                isAdd -> ObsidianColors.SemanticGreenBg
                isDel -> ObsidianColors.SemanticRedBg
                isHunk -> ObsidianColors.AccentGlow
                else -> Color.Transparent
            }
            val fg = when {
                isAdd -> ObsidianColors.SemanticGreen
                isDel -> ObsidianColors.SemanticRed
                isHunk -> ObsidianColors.AccentBlue
                else -> ObsidianColors.TextPrimary
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bg)
                    .padding(horizontal = 12.dp, vertical = 1.dp)
            ) {
                Text(
                    text = line.ifEmpty { " " },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.5.sp,
                    color = fg
                )
            }
        }
    }
}

@Composable
fun MarkdownMessageContent(
    text: String,
    onCopyCode: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val blocks = parseMarkdownBlocks(text)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.CodeBlock -> {
                    val isDiff = block.lang.equals("diff", ignoreCase = true) ||
                        block.lang.equals("patch", ignoreCase = true)
                    Surface(
                        color = ObsidianColors.SurfaceCode,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(ObsidianColors.SurfaceCard)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(if (isDiff) ObsidianColors.SemanticGreen else ObsidianColors.AccentBlue)
                                    )
                                    Text(
                                        text = block.lang.lowercase(),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = ObsidianColors.TextSecondary
                                    )
                                }
                                Surface(
                                    color = ObsidianColors.SurfaceElevated,
                                    shape = RoundedCornerShape(6.dp),
                                    border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                                    modifier = Modifier.clickable { onCopyCode(block.code) }
                                ) {
                                    Text(
                                        text = "复制",
                                        fontSize = 10.5.sp,
                                        color = ObsidianColors.TextSecondary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            HorizontalDivider(color = ObsidianColors.BorderHair)
                            DiffOrCodeLines(code = block.code, isDiff = isDiff)
                        }
                    }
                }

                is MdBlock.TextBlock -> {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        for (rawLine in block.lines) {
                            val trimmed = rawLine.trim()
                            if (trimmed.isEmpty()) {
                                Spacer(Modifier.height(2.dp))
                                continue
                            }
                            when {
                                trimmed.startsWith("### ") -> Text(
                                    text = trimmed.removePrefix("### "),
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ObsidianColors.AccentBlue,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                                trimmed.startsWith("## ") -> Text(
                                    text = trimmed.removePrefix("## "),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ObsidianColors.TextPrimary,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                                trimmed.startsWith("# ") -> Text(
                                    text = trimmed.removePrefix("# "),
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = ObsidianColors.TextPrimary,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                                trimmed.startsWith("> ") -> Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(2.5.dp)
                                            .height(18.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(ObsidianColors.AccentBlue.copy(alpha = 0.7f))
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = buildInlineMarkdown(trimmed.removePrefix("> ")),
                                        fontSize = 13.5.sp,
                                        lineHeight = 20.sp,
                                        color = ObsidianColors.TextSecondary
                                    )
                                }
                                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> Row(
                                    modifier = Modifier.padding(start = 2.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 8.dp, end = 8.dp)
                                            .size(4.5.dp)
                                            .clip(CircleShape)
                                            .background(ObsidianColors.AccentBlue.copy(alpha = 0.8f))
                                    )
                                    Text(
                                        text = buildInlineMarkdown(trimmed.drop(2)),
                                        fontSize = 14.sp,
                                        lineHeight = 21.5.sp,
                                        color = ObsidianColors.TextPrimary
                                    )
                                }
                                else -> Text(
                                    text = buildInlineMarkdown(rawLine),
                                    fontSize = 14.sp,
                                    lineHeight = 21.5.sp,
                                    color = ObsidianColors.TextPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
