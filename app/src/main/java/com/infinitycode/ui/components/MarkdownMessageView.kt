package com.infinitycode.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.infinitycode.ui.theme.JetBrainsMonoFamily
import com.infinitycode.ui.theme.SyntaxComment
import com.infinitycode.ui.theme.SyntaxKeyword
import com.infinitycode.ui.theme.SyntaxNumber
import com.infinitycode.ui.theme.SyntaxString
import com.infinitycode.ui.theme.SyntaxType
import com.infinitycode.ui.theme.TerminalSurface
import com.infinitycode.ui.theme.TerminalText
import kotlinx.coroutines.delay

import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider

internal sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
    data class BulletItem(val text: String) : MarkdownBlock()
    data class CodeFence(val language: String, val code: String) : MarkdownBlock()
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock()
}

private val TABLE_SEPARATOR_REGEX = Regex("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?$")

private fun splitTableRowCells(line: String): List<String> {
    var trimmed = line.trim()
    if (trimmed.startsWith("|")) trimmed = trimmed.substring(1)
    if (trimmed.endsWith("|")) trimmed = trimmed.dropLast(1)
    return trimmed.split('|').map { it.trim() }
}

internal fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    if (markdown.isEmpty()) return emptyList()
    val lines = markdown.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    val paragraphBuf = StringBuilder()

    fun flushParagraph() {
        val txt = paragraphBuf.toString().trimEnd()
        if (txt.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(txt))
            paragraphBuf.setLength(0)
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```")) {
            flushParagraph()
            val lang = trimmed.removePrefix("```").trim()
            val codeBuf = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(lines[i])
                i++
            }
            blocks.add(MarkdownBlock.CodeFence(lang, codeBuf.toString()))
            i++
            continue
        }

        if (trimmed.isEmpty()) {
            flushParagraph()
            i++
            continue
        }

        val headingMatch = Regex("^(#{1,4})\\s+(.*)$").find(trimmed)
        if (headingMatch != null) {
            flushParagraph()
            blocks.add(
                MarkdownBlock.Heading(
                    level = headingMatch.groupValues[1].length,
                    text = headingMatch.groupValues[2].trim(),
                )
            )
            i++
            continue
        }

        val bulletMatch = Regex("^(?:[-*+]|\\d+\\.)\\s+(.*)$").find(trimmed)
        if (bulletMatch != null) {
            flushParagraph()
            blocks.add(MarkdownBlock.BulletItem(bulletMatch.groupValues[1]))
            i++
            continue
        }

        // GFM Markdown table: header line containing '|', followed by separator line of dashes/pipes.
        if (trimmed.contains('|') && i + 1 < lines.size) {
            val nextTrimmed = lines[i + 1].trim()
            if (nextTrimmed.contains('-') && TABLE_SEPARATOR_REGEX.matches(nextTrimmed)) {
                val headers = splitTableRowCells(trimmed)
                if (headers.isNotEmpty()) {
                    flushParagraph()
                    i += 2
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size) {
                        val rowTrimmed = lines[i].trim()
                        if (rowTrimmed.isEmpty() || !rowTrimmed.contains('|')) break
                        val cells = splitTableRowCells(rowTrimmed)
                        val normalized = List(headers.size) { idx -> cells.getOrElse(idx) { "" } }
                        rows.add(normalized)
                        i++
                    }
                    blocks.add(MarkdownBlock.Table(headers = headers, rows = rows))
                    continue
                }
            }
        }

        if (paragraphBuf.isNotEmpty()) paragraphBuf.append('\n')
        paragraphBuf.append(line)
        i++
    }
    flushParagraph()
    return blocks
}

@Composable
fun MarkdownMessageView(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val accentColor = MaterialTheme.colorScheme.primary
    val inlineCodeBg = accentColor.copy(alpha = 0.11f)

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEachIndexed { index, block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleSmall
                        }
                        val annotated = remember(block.text, inlineCodeBg, accentColor) {
                            parseInlineMarkdown(block.text, inlineCodeBg, accentColor)
                        }
                        Text(
                            text = annotated,
                            style = style.copy(fontWeight = FontWeight.Bold),
                            color = textColor,
                        )
                    }

                    is MarkdownBlock.Paragraph -> {
                        val annotated = remember(block.text, inlineCodeBg, accentColor) {
                            parseInlineMarkdown(block.text, inlineCodeBg, accentColor)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = textColor,
                        )
                    }

                    is MarkdownBlock.BulletItem -> {
                        val annotated = remember(block.text, inlineCodeBg, accentColor) {
                            parseInlineMarkdown(block.text, inlineCodeBg, accentColor)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.bodyMedium,
                                color = accentColor,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                color = textColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MarkdownBlock.CodeFence -> {
                        SyntaxHighlightedCodeBlock(
                            language = block.language,
                            code = block.code,
                            blockIndex = index,
                        )
                    }

                    is MarkdownBlock.Table -> {
                        MarkdownTableView(
                            headers = block.headers,
                            rows = block.rows,
                            blockIndex = index,
                            inlineCodeBg = inlineCodeBg,
                            accentColor = accentColor,
                            textColor = textColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownTableView(
    headers: List<String>,
    rows: List<List<String>>,
    blockIndex: Int,
    inlineCodeBg: Color,
    accentColor: Color,
    textColor: Color,
) {
    val borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    val headerBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    val zebraBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("markdown_table_$blockIndex"),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(headerBg),
                ) {
                    headers.forEach { header ->
                        val annotated = remember(header, inlineCodeBg, accentColor) {
                            parseInlineMarkdown(header, inlineCodeBg, accentColor)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = textColor,
                            modifier = Modifier
                                .widthIn(min = 92.dp, max = 220.dp)
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }

                HorizontalDivider(color = borderColor)

                rows.forEachIndexed { rowIdx, row ->
                    if (rowIdx > 0) {
                        HorizontalDivider(color = borderColor.copy(alpha = 0.55f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (rowIdx % 2 == 1) zebraBg else Color.Transparent),
                    ) {
                        row.forEach { cell ->
                            val annotated = remember(cell, inlineCodeBg, accentColor) {
                                parseInlineMarkdown(cell, inlineCodeBg, accentColor)
                            }
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = textColor,
                                modifier = Modifier
                                    .widthIn(min = 92.dp, max = 220.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyntaxHighlightedCodeBlock(
    language: String,
    code: String,
    blockIndex: Int,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    val highlighted = remember(code, language) { highlightCode(code) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("code_block_$blockIndex"),
        shape = MaterialTheme.shapes.medium,
        color = TerminalSurface,
        border = BorderStroke(1.dp, Color(0xFF1E293B)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF172033))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = language.ifBlank { "code" }.lowercase(),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFamily),
                    color = SyntaxComment,
                )
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    },
                    modifier = Modifier.testTag("copy_code_button_$blockIndex"),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = if (copied) "Code copied" else "Copy code",
                        tint = if (copied) SyntaxString else TerminalText,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (copied) "Copied" else "Copy code",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (copied) SyntaxString else TerminalText,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = JetBrainsMonoFamily,
                        lineHeight = 19.sp,
                    ),
                    color = TerminalText,
                )
            }
        }
    }
}

private fun parseInlineMarkdown(
    text: String,
    inlineCodeBg: Color,
    accentColor: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end != -1) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(text[i++])
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end != -1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = JetBrainsMonoFamily,
                            background = inlineCodeBg,
                            color = accentColor,
                            fontSize = 13.sp,
                        )
                    ) {
                        append(" ${text.substring(i + 1, end)} ")
                    }
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }
            text[i] == '*' && (i + 1 < text.length && text[i + 1] != ' ') -> {
                val end = text.indexOf('*', i + 1)
                if (end != -1) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }
            else -> append(text[i++])
        }
    }
}

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "sealed", "data", "enum", "override",
    "suspend", "return", "if", "else", "when", "for", "while", "try", "catch", "finally", "import",
    "package", "private", "public", "internal", "protected", "companion", "null", "true", "false",
    "function", "const", "let", "async", "await", "export", "default", "from", "type", "extends",
    "def", "lambda", "with", "as", "in", "not", "and", "or", "None", "True", "False", "self",
    "fn", "pub", "struct", "impl", "match", "mut", "use", "mod", "crate", "int", "void", "bool",
)

private val TOKEN_REGEX = Regex(
    """(//[^\n]*|#[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b\d+(?:\.\d+)?\b|\b[A-Za-z_][A-Za-z0-9_]*\b)"""
)

internal fun highlightCode(code: String): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (match in TOKEN_REGEX.findAll(code)) {
        if (match.range.first > cursor) {
            append(code.substring(cursor, match.range.first))
        }
        val token = match.value
        val style = when {
            token.startsWith("//") || token.startsWith("#") -> SpanStyle(color = SyntaxComment, fontStyle = FontStyle.Italic)
            token.startsWith("\"") || token.startsWith("'") -> SpanStyle(color = SyntaxString)
            token[0].isDigit() -> SpanStyle(color = SyntaxNumber)
            token in CODE_KEYWORDS -> SpanStyle(color = SyntaxKeyword, fontWeight = FontWeight.SemiBold)
            token[0].isUpperCase() && token.length > 1 -> SpanStyle(color = SyntaxType)
            else -> null
        }
        if (style != null) {
            withStyle(style) { append(token) }
        } else {
            append(token)
        }
        cursor = match.range.last + 1
    }
    if (cursor < code.length) {
        append(code.substring(cursor))
    }
}
