package com.infinitycode.ui.screens

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CodeOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.ImageNotSupported
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import com.infinitycode.R
import com.infinitycode.editor.EditorFontFamily
import com.infinitycode.editor.EditorThemePreset
import com.infinitycode.editor.ProblemSeverity
import androidx.core.graphics.ColorUtils
import com.infinitycode.editor.antigem.AntiGemLanguages
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import com.infinitycode.viewmodel.EditorTabState
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.PublishSearchResultEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticProvider
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.delay

private class EditorHostTracker {
    var lastTabId: String? = null
    var lastContentVersion: Int = -1
    var lastTheme: EditorThemePreset? = null
    var lastExtension: String? = null
    var lastFontFamily: EditorFontFamily? = null
    var lastFontSizeSp: Float = -1f
    var lastTabWidth: Int = -1
    var lastWordWrap: Boolean? = null
    var lastShowWhitespace: Boolean? = null
    var lastShowLineNumbers: Boolean? = null
    var lastReadOnly: Boolean? = null
    var lastDiagnosticsHash: Int = 0
    var suppressChangeEvents: Boolean = false
}

@SuppressLint("ClickableViewAccessibility")
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AntiGemCodeEditorHost(
    tab: EditorTabState,
    themePreset: EditorThemePreset,
    fontFamily: EditorFontFamily,
    fontSizeSp: Float,
    tabWidth: Int,
    wordWrap: Boolean,
    showWhitespace: Boolean,
    showLineNumbers: Boolean,
    onEditorReady: (CodeEditor?) -> Unit,
    onTextChanged: (String) -> Unit,
    onCursorChanged: (Int, Int) -> Unit,
    onSearchStatsChanged: (Int, Int) -> Unit,
    onPinchFontSizeChanged: (Float) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val cappedFontScale = density.fontScale.coerceIn(0.85f, 1.15f)
    val effectiveFontSp = (fontSizeSp * cappedFontScale).coerceIn(10f, 32f)

    val latestTab by rememberUpdatedState(tab)
    val latestOnTextChanged by rememberUpdatedState(onTextChanged)
    val latestOnCursorChanged by rememberUpdatedState(onCursorChanged)
    val latestOnSearchStatsChanged by rememberUpdatedState(onSearchStatsChanged)
    val latestOnPinchFontSizeChanged by rememberUpdatedState(onPinchFontSizeChanged)
    val latestCappedFontScale by rememberUpdatedState(cappedFontScale)
    val latestOnEditorReady by rememberUpdatedState(onEditorReady)
    val tracker = remember { EditorHostTracker() }

    val jetbrainsTypeface = remember(context) {
        runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull()
            ?: Typeface.MONOSPACE
    }

    var hostEditor by remember { mutableStateOf<CodeEditor?>(null) }

    // Keep the caret above the software keyboard. Sora is a plain Android view and does not
    // always react to the Compose IME inset animation, so ask it explicitly after the inset lands.
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible, hostEditor) {
        if (imeVisible) {
            delay(140)
            hostEditor?.ensureSelectionVisible()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            latestOnEditorReady(null)
            runCatching { hostEditor?.release() }
        }
    }

    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .testTag("antigem_code_editor"),
        factory = { ctx ->
            CodeEditor(ctx).apply {
                isScalable = true
                isHighlightCurrentLine = true
                isHighlightCurrentBlock = true
                props.symbolPairAutoCompletion = true
                props.autoIndent = true
                // 0.24.7 APIs used by the upstream editor sample: pinned scope headers make
                // long files much easier to navigate on a phone, and animated completion
                // keeps the popup from obscuring the caret while typing.
                props.stickyScroll = true
                props.stickyScrollMaxLines = 2
                getComponent(EditorAutoCompletion::class.java).setEnabledAnimation(true)
                setLineSpacing(2f, 1.18f)

                subscribeAlways(ContentChangeEvent::class.java) {
                    if (!tracker.suppressChangeEvents && isEditable) {
                        latestOnTextChanged(text.toString())
                    }
                }
                subscribeAlways(SelectionChangeEvent::class.java) { event ->
                    val pos = event.left
                    latestOnCursorChanged(pos.line + 1, pos.column + 1)
                }
                subscribeAlways(PublishSearchResultEvent::class.java) {
                    latestOnSearchStatsChanged(
                        searcher.currentMatchedPositionIndex,
                        searcher.matchedPositionCount,
                    )
                }

                // 0.24.7 replaced the writable diagnostics property with providers. Reading the
                // latest tab lazily keeps markers in sync with agent edits and new saves.
                registerDiagnosticProvider(
                    DiagnosticProvider { container ->
                        val tab = latestTab
                        if (tab.problems.isEmpty()) return@DiagnosticProvider
                        val textContent = text
                        val maxLines = textContent.lineCount.coerceAtLeast(1)
                        for (problem in tab.problems) {
                            val lineIdx = (problem.line - 1).coerceIn(0, maxLines - 1)
                            val lineLen = textContent.getColumnCount(lineIdx)
                            val colIdx = (problem.column - 1).coerceIn(0, lineLen)
                            val startOffset = textContent.getCharIndex(lineIdx, colIdx)
                            val endOffset = textContent.getCharIndex(
                                lineIdx,
                                (colIdx + 1).coerceAtMost(lineLen),
                            ).coerceAtLeast(startOffset)
                            val sev = when (problem.severity) {
                                ProblemSeverity.ERROR -> DiagnosticRegion.SEVERITY_ERROR
                                ProblemSeverity.WARNING -> DiagnosticRegion.SEVERITY_WARNING
                                ProblemSeverity.INFO -> DiagnosticRegion.SEVERITY_TYPO
                            }
                            container.addDiagnostic(
                                DiagnosticRegion(
                                    startOffset,
                                    endOffset,
                                    sev,
                                    0L,
                                    DiagnosticDetail(problem.source, problem.message, emptyList(), null),
                                )
                            )
                        }
                    }
                )

                setOnTouchListener { _, motionEvent ->
                    val action = motionEvent.actionMasked
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                        val spPerPx = ctx.resources.displayMetrics.scaledDensity.coerceAtLeast(1f)
                        val scale = latestCappedFontScale.coerceAtLeast(0.5f)
                        val currentUnscaledSp = (textSizePx / spPerPx) / scale
                        if (abs(currentUnscaledSp - tracker.lastFontSizeSp) >= 0.5f) {
                            tracker.lastFontSizeSp = currentUnscaledSp
                            latestOnPinchFontSizeChanged(currentUnscaledSp)
                        }
                    }
                    false
                }

                addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                    val editor = view as? CodeEditor ?: return@addOnLayoutChangeListener
                    if (editor.hasFocus()) {
                        editor.post { runCatching { editor.ensureSelectionVisible() } }
                    }
                }

                hostEditor = this
                onEditorReady(this)
            }
        },
        update = { editor ->
            if (hostEditor !== editor) {
                hostEditor = editor
                latestOnEditorReady(editor)
            }

            if (tracker.lastTheme != themePreset || tracker.lastExtension != latestTab.extension) {
                applyAntiGemThemeAndLanguage(
                    editor = editor,
                    themePreset = themePreset,
                    extension = latestTab.extension,
                )
                tracker.lastTheme = themePreset
                tracker.lastExtension = latestTab.extension
            }

            if (tracker.lastFontFamily != fontFamily) {
                val tf = when (fontFamily) {
                    EditorFontFamily.JETBRAINS_MONO -> jetbrainsTypeface
                    EditorFontFamily.SYSTEM_MONOSPACE -> Typeface.MONOSPACE
                    EditorFontFamily.SANS_SERIF -> Typeface.SANS_SERIF
                }
                editor.typefaceText = tf
                editor.typefaceLineNumber = tf
                tracker.lastFontFamily = fontFamily
            }

            if (abs(tracker.lastFontSizeSp - fontSizeSp) >= 0.1f) {
                editor.setTextSize(effectiveFontSp)
                tracker.lastFontSizeSp = fontSizeSp
            }

            if (tracker.lastTabWidth != tabWidth) {
                editor.tabWidth = tabWidth
                tracker.lastTabWidth = tabWidth
            }

            if (tracker.lastWordWrap != wordWrap) {
                editor.isWordwrap = wordWrap
                tracker.lastWordWrap = wordWrap
            }

            if (tracker.lastShowWhitespace != showWhitespace) {
                editor.nonPrintablePaintingFlags = if (showWhitespace) {
                    CodeEditor.FLAG_DRAW_WHITESPACE_LEADING or
                        CodeEditor.FLAG_DRAW_WHITESPACE_INNER or
                        CodeEditor.FLAG_DRAW_WHITESPACE_TRAILING
                } else {
                    0
                }
                tracker.lastShowWhitespace = showWhitespace
            }

            if (tracker.lastShowLineNumbers != showLineNumbers) {
                editor.isLineNumberEnabled = showLineNumbers
                tracker.lastShowLineNumbers = showLineNumbers
            }

            if (tracker.lastReadOnly != latestTab.isLargeFileReadOnly) {
                editor.isEditable = !latestTab.isLargeFileReadOnly
                tracker.lastReadOnly = latestTab.isLargeFileReadOnly
            }

            val tabChanged = tracker.lastTabId != latestTab.id
            val versionChanged = tracker.lastContentVersion != latestTab.contentVersion
            if (tabChanged || versionChanged) {
                tracker.lastTabId = latestTab.id
                tracker.lastContentVersion = latestTab.contentVersion
                val currentText = editor.text.toString()
                if (currentText != latestTab.content) {
                    tracker.suppressChangeEvents = true
                    try {
                        editor.setText(latestTab.content)
                    } finally {
                        tracker.suppressChangeEvents = false
                    }
                }
            }

            val diagHash = latestTab.problems.hashCode()
            if (tracker.lastDiagnosticsHash != diagHash) {
                tracker.lastDiagnosticsHash = diagHash
                editor.invalidateDiagnostics()
            }
        },
    )
}

@Composable
fun EditorImagePreview(
    tab: EditorTabState,
    onRevealInFileManager: () -> Unit,
) {
    val bitmap = remember(tab.imageFilePath, tab.diskSha256) {
        val path = tab.imageFilePath ?: return@remember null
        val file = File(path)
        if (!file.exists()) return@remember null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            val sample = if (maxDim > 2048) (maxDim / 1024).coerceAtLeast(2) else 1
            BitmapFactory.Options().apply { inSampleSize = sample }.let { opts ->
                BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
            }
        }.getOrNull()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(20.dp)
            .testTag("editor_image_preview"),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    tonalElevation = 2.dp,
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "Preview of ${tab.displayName}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.padding(8.dp),
                    )
                }
                Text(
                    text = "${tab.displayName} · ${tab.totalFileBytes / 1024} KB",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = onRevealInFileManager) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reveal in File Manager")
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Rounded.ImageNotSupported,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
                Text(
                    text = "Unable to decode image preview for ${tab.displayName}.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                OutlinedButton(onClick = onRevealInFileManager) {
                    Text("Open in File Manager")
                }
            }
        }
    }
}

@Composable
fun EditorBinaryFileView(
    tab: EditorTabState,
    onOpenInFileManager: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp)
            .testTag("editor_binary_file_view"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.CodeOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Binary file cannot be edited as text",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = tab.binaryNoticeMessage
                ?: "\"${tab.displayName}\" is a binary file (${tab.totalFileBytes} bytes).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onOpenInFileManager) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Open in File Manager")
        }
    }
}

/**
 * AntiGem-style theme + language application: starts from the preset's built-in Sora
 * scheme, then moves syntax colors until they are readable on the editor background
 * (AntiGem's contrast rule), and picks the language via [AntiGemLanguages].
 */
private fun applyAntiGemThemeAndLanguage(
    editor: CodeEditor,
    themePreset: EditorThemePreset,
    extension: String,
) {
    editor.colorScheme = buildAntiGemColorScheme(themePreset)
    editor.setEditorLanguage(AntiGemLanguages.languageForExtension(extension))
}

private fun buildAntiGemColorScheme(preset: EditorThemePreset): EditorColorScheme {
    val scheme = preset.createColorScheme()
    val bg = scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND) or 0xFF000000.toInt()
    fun adjust(id: Int, minContrast: Double) {
        scheme.setColor(id, readableColor(scheme.getColor(id), bg, minContrast))
    }
    adjust(EditorColorScheme.TEXT_NORMAL, 4.5)
    adjust(EditorColorScheme.IDENTIFIER_NAME, 4.5)
    adjust(EditorColorScheme.KEYWORD, 3.0)
    adjust(EditorColorScheme.LITERAL, 3.0)
    adjust(EditorColorScheme.COMMENT, 2.5)
    adjust(EditorColorScheme.OPERATOR, 3.0)
    adjust(EditorColorScheme.FUNCTION_NAME, 3.0)
    adjust(EditorColorScheme.ANNOTATION, 3.0)
    adjust(EditorColorScheme.HTML_TAG, 3.0)
    adjust(EditorColorScheme.ATTRIBUTE_NAME, 3.0)
    return scheme
}

/** [color] (made opaque) if it reaches [minContrast] on [bg]; otherwise the same hue shifted until it does. */
private fun readableColor(color: Int, bg: Int, minContrast: Double): Int {
    var c = color or 0xFF000000.toInt()
    if (ColorUtils.calculateContrast(c, bg) >= minContrast) return c
    val towardDark = ColorUtils.calculateLuminance(bg) >= 0.4
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(c, hsl)
    repeat(25) {
        hsl[2] = (hsl[2] + if (towardDark) -0.04f else 0.04f).coerceIn(0f, 1f)
        c = ColorUtils.HSLToColor(hsl)
        if (ColorUtils.calculateContrast(c, bg) >= minContrast) return c
    }
    return if (towardDark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
}
