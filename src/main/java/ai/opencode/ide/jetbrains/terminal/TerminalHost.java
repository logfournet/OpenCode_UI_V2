package ai.opencode.ide.jetbrains.terminal;

import com.intellij.openapi.Disposable;
import com.intellij.ui.content.Content;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.event.KeyEvent;

/**
 * Thin abstraction over the two terminal implementations the IDE can host:
 * <ul>
 *   <li>{@link ClassicTerminalHost} - the JediTerm widget from the classic
 *       terminal engine (2024.3 - 2025.x, still shipped as a deprecated
 *       fallback in 2026.3).</li>
 *   <li>{@link ReworkedTerminalHost} - the editor-based reworked terminal
 *       (`com.intellij.terminal.frontend.*`) that became the default engine in
 *       2026.3.</li>
 * </ul>
 *
 * <p>The OpenCode TUI only needs a handful of primitives: write bytes, read the
 * buffer, detect the alternate screen, hook keys and the mouse wheel, and know
 * the shell process. Everything else (key sequences, scroll bindings, TUI
 * launch, file drop, copy-as-markdown) lives in {@code OpenCodeService} and is
 * shared between both hosts.</p>
 */
public interface TerminalHost extends Disposable {

    /** AWT component that draws the terminal. */
    JComponent getComponent();

    /**
     * Content currently hosting the terminal inside a tool window, or
     * {@code null} when the widget is detached.
     */
    @Nullable Content getContent();

    /** Write raw bytes to the terminal's PTY (control sequences, pasted text). */
    void sendBytes(byte[] payload);

    /** Write text to the terminal's PTY. */
    void sendText(String text);

    /** Full text currently in the terminal buffer, or {@code null} when unavailable. */
    @Nullable String getText();

    /** True when the terminal is showing the alternate screen (full-screen TUI). */
    boolean isAlternateScreen();

    /** Bytes for a special key (e.g. {@link KeyEvent#VK_PAGE_UP}) in this terminal's encoding. */
    byte[] encodeKey(int keyCode);

    /**
     * Hook into key events before the terminal forwards them to the PTY.
     * Returning {@code true} from {@link KeyHook#handle} consumes the event
     * (the host then does NOT forward the key by itself).
     */
    void addKeyHook(KeyHook hook);

    /**
     * Translate mouse-wheel events over the TUI into the TUI's own scroll
     * bindings (line scroll / page scroll) while the alternate screen is
     * active. Plain terminal scrollback keeps its native wheel behaviour.
     */
    void installWheelScroll();

    /** Shell process handle backing this session, or {@code null} when unknown. */
    @Nullable ProcessHandle getProcessHandle();

    /** Terminate the session and release the widget. */
    void close();

    @FunctionalInterface
    interface KeyHook {
        /** @return true when the event was handled and must not reach the terminal. */
        boolean handle(KeyEvent event);
    }
}
