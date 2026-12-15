package com.termux.view;

import com.termux.terminal.TerminalEmulator;

/**
 * Minimal session surface {@link TerminalView} needs, backed by Infinity Code's
 * TermuxEmulatorBridge (PRoot PTY) instead of a JNI TerminalSession process.
 */
public interface TermuxSessionBridge {
    TerminalEmulator getEmulator();

    void write(String text);

    void writeCodePoint(boolean prependEscape, int codePoint);

    void updateSize(int columns, int rows);

    void onPasteTextFromClipboard();

    void onCopyTextToClipboard(String text);
}
