# Terminal & Editor replacement (AntiGem-derived) — migration plan

Tag to return to: **`pre-antigem-terminal-editor`**

## 1. Licence gate (done, first)

| Component | Licence | Verdict for Infinity Code |
|---|---|---|
| Infinity Code (`LICENSE`) | **GPL-3.0-or-later** by default (owner may pick MIT/Apache; not chosen) | Our project is GPLv3-compatible |
| AntiGem standalone (`antigem-standalone/LICENSE`) | **GPLv3** (canonical text) | Copying/adapting is compatible with our GPL-3.0-or-later project |
| Termux `terminal-emulator`, `terminal-view` | **Apache-2.0** (termux-app `LICENSE.md` exception) | Compatible; attribution required |
| Termux `termux-shared` (only if pulled transitively) | GPLv3-or-later + exceptions | Compatible |
| Rosemoe Sora editor (already used) | LGPL-2.1 | Compatible; keep **0.24.7** (reference used 0.23.6) |

**Decision:** we may reuse AntiGem source (GPLv3) and the Termux terminal libraries (Apache-2.0) in Infinity Code, provided Infinity Code stays GPL-3.0-or-later and the notices are updated. We will **not** downgrade Sora; we keep 0.24.7 + TextMate.

**Practical constraint:** the reference builds the Termux emulator from an **empty git submodule** (`termux-terminal-emulator/`) with `ndkBuild`/`Android.mk`, and this machine has **no NDK installed**. Two options:

- **(A, recommended)** depend on the published JitPack modules `com.github.termux.termux-app:terminal-emulator` and `:terminal-view` (Apache-2.0), pinned to a tag (v0.118.3 stable).
- **(B)** vendor the Apache-2.0 Java sources of both modules and keep building without the JNI (we do not use Termux's process spawning; our PRoot PTY supervisor keeps doing that).

Both keep our PTY/PRoot process layer. A is less code; B avoids build-time network and transitive GPL code.

## 2. What our terminal/editor do today

### Terminal
- `terminal/PtyTerminalSession.kt` — real PTY created **inside the guest** by a Python supervisor (`pty.openpty()`), so `isatty()`/`vim`/`nano` work; `TIOCSWINSZ` + `SIGWINCH`; in-band resize `OSC 9999`; Ctrl+C; raw byte write; scrollback snapshot; `getCopyableText()`; process exit code sideband.
- `terminal/TerminalScreenBuffer.kt` — pure-Kotlin VT100/xterm-256 screen buffer: 16/256/truecolor SGR, bold/italic/underline/inverse, cursor, alternate screen (`?1049/?47`), scrollback, resize, viewport capture, plain-text, text-between, soft-wrap, OSC.
- `terminal/TerminalInputEncoder.kt`, `terminal/Utf8StreamDecoder.kt`.
- `ui/terminal/TerminalView.kt` — canvas renderer: cells, selection, cursor, scrollbar; `scrollToBottom`, `update(...)`.
- `viewmodel/TerminalViewModel.kt` — tabs list (`TerminalTabState`), create/select/close, `ensureAtLeastOneTab`, `bindProject` (working dir), send text/bytes, special sequences, Ctrl/Alt sticky, resize, clear, kill, restart, copy; publishes `EnvironmentCoordinator.updateTerminalSessionCount(tabs.size)` → foreground-service notification.
- `ui/screens/TerminalScreen.kt` — horizontal tab strip, key bar (Esc/Tab/Enter/Bksp/Ctrl/Alt/arrows/Ctrl+C), 44dp command field, viewport, local-server banner, error banner, terminal palette `theme/TerminalPalette.kt` (light/dark).
- Settings: `TERMINAL_FONT_SIZE_SP` (9–20) in `InstallPreferencesRepository`; terminal font size in Settings screen.

### Editor
- `viewmodel/EditorViewModel.kt` (1634 lines) — tabs/dirty tracking; `readFileSafely`; SHA-256; `reconcileExternalDiskChange` (conflict-protected); `saveTabToDisk`; explorer; per-project workspace restore; prefs; AI actions producing diffs; large-file guard.
- `editor/EditorWorkspaceStore.kt` — preferences (theme, font family, size, tab width, word wrap, whitespace, line numbers) and per-project open tabs/expanded dirs/recent files.
- `editor/EditorExplorerEngine.kt`, `editor/LineDiffEngine.kt`, `editor/SoraSyntaxLanguage.kt`, `editor/TextMateEditorRegistry.kt`.
- `ui/screens/SoraCodeEditorHost.kt` — Sora 0.24.7 + TextMate, diagnostics, sticky scroll, autocompletion, pinch font size, IME caret reveal.
- `ui/screens/EditorScreen.kt` + `EditorExplorerDrawer.kt` + `EditorDialogsAndBars.kt` — top bar (back/title/explorer/save/overflow), tab strip, find & replace, banners (external conflict, large file, error), image preview, binary view, status strip.
- Chat/Git/File Manager open files through `EditorViewModel.openFileFrom*`.

### Who depends on them (must keep working)
- Terminal: only `TerminalViewModel`/`TerminalScreen` and `MainWorkspaceShell`; `EnvironmentCoordinator.updateTerminalSessionCount` for the notification.
- Command running for installers/REA/agents is **separate** from the terminal UI: `engine/ProotRunner.kt` + `service/LinuxEnvironmentService.kt`, used by `analysis/AnalysisToolManager.kt`, `rea/ReaRuntime.kt`, `mcp/local/LocalMcpServer.kt`, `mcp/local/TerminalToolset.kt`, `mcp/RootfsMcpServerStore.kt`. The terminal replacement must not change these.
- Editor: `MainActivity` wiring, chat "open in editor", File Manager, Git Client (diff), `EditorViewModel` callers.

## 3. AntiGem delta (what they have that we do not)

Terminal: real Termux xterm emulator (`TerminalEmulator`/`TerminalView`), multi-session **sessions drawer** with create/rename/close/running state, **background keep-alive + reattach**, foreground-service session count, **extra-keys row + full extra-keys editor** (add/reorder/alias/import/export), tmux control parser, floating inspector, links, sixel/bitmaps, selection handles, theme switch (app theme vs Termux palette).
Editor: explicit **file path bar**, `ProjectSidebar` tree, **New Project dialog**, **unified diff viewer** for agent edits, **HTML preview**, **image viewer**, `UniversalCodeLanguage` mapping, `CodeSyntaxHighlighter`, tabbed `IdeScreen`.

## 4. Plan (staged commits)

1. `stage1-terminal-decisions` — pure-Kotlin, JVM-tested: session registry state machine + extra-keys model (add/reorder/validate/parse), feature switch.
2. `stage1-editor-decisions` — pure-Kotlin, JVM-tested: tab/buffer state, dirty tracking, language mapping, atomic-save + recovery plan, migration of old settings/open files.
3. `stage1-terminal-ui` — Termux-based terminal view + sessions drawer + extra-keys row behind the switch (old terminal still primary).
4. `stage1-editor-ui` — AntiGem-style editor chrome (path bar, tabs, sidebar, diff/preview/viewers) behind the switch.
5. `stage2-switch` — flip defaults to the new terminal/editor; keep old code present.
6. **Stop and report** for phone checks. Only after the user says "delete the old ones": `stage3-remove-terminal`, `stage3-remove-editor`, `stage3-remove-dead-code-settings-strings`.

Data to preserve across the switch: editor preferences, per-project open tabs/expanded dirs/recent files, terminal font size, any new terminal session settings; unsaved editor buffers via draft persistence.

Never removed without a note: every existing terminal/editor feature listed in §2 (sessions/tabs, extra keys, copy/paste, font size, colours, scrollback, links, resize, background sessions, wake lock, file open paths, search, themes, settings).

## 5. Artifact pinning and integrity

The two Termux modules are pinned to JitPack tag `v0.118.3` in `gradle/libs.versions.toml`
(`termuxTerminal = "v0.118.3"`), and the resolved AARs are hashed on every build.

- `gradle/termux-artifacts.sha256` records the file names, hashes and how they were obtained.
- `verifyTermuxArtifacts` (registered in `app/build.gradle.kts`, wired into `preBuild`) re-hashes
  the resolved `debugRuntimeClasspath` artifacts and fails the build on any difference, missing
  artifact, or network substitution that changes the bytes.
- Hashes were obtained with `sha256sum` on the two `.aar` files Gradle resolved into
  `~/.gradle/caches/modules-2/files-2.1/com.github.termux.termux-app/...` after the dependencies
  were first resolved by `./gradlew :app:dependencies --configuration debugRuntimeClasspath`.
  `TerminalSession` from `terminal-emulator` is not used (it is `final` and spawns its own
  subprocess via JNI); only `TerminalEmulator`/`TerminalRenderer` and the style buffer are used, so
  our PRoot PTY supervisor stays the only process layer.

## 6. Stage 1 progress log

| Step | Status |
|---|---|
| Terminal session registry + extra-keys model (JVM tests) | done (`f574902`) |
| Editor tab/save/draft decisions (JVM tests) | done (`86b5fa3`) |
| Termux AARs wired + checksum verification | done (`c5de56c`, checksums added) |
| `TermuxEmulatorBridge` + `InfinityTerminalView` | done |
| `IdeTerminalPane` (drawer, extra keys, toolbar) | done, behind `useIdeTerminal` |
| `IdeEditorScreen` (path bar, tabs, sidebar, find, previews, diffs) | done, behind `useIdeEditor` |
| Developer switches in Settings → About | done; default **on** in Stage 2, off selects the classic UI |
| Stage 2 default flip | done: switches default **on**, classic UI reachable by turning them off |
| Stage 3 removal | not started (needs the exact instruction “delete the old ones”) |

Stage 2 gate: `com.infinitycode.mcp.*` (124), `com.infinitycode.rea.*` (74),
`com.infinitycode.terminal.*` (32) and `com.infinitycode.editor.ide.*` (13) = **243 tests, 0 failures**;
`:app:assembleDebug` produced `app-debug.apk`. Phone checks are still pending (see final report).
