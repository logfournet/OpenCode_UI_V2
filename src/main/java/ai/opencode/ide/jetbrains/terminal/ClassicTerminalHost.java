package ai.opencode.ide.jetbrains.terminal;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.ui.content.Content;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.terminal.ShellTerminalWidget;

import javax.swing.JComponent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;

/**
 * Classic JediTerm-based terminal host (IntelliJ Platform 2024.3 - 2025.x, and
 * the deprecated fallback still present in 2026.3).
 */
public final class ClassicTerminalHost implements TerminalHost {

    private static final Logger LOG = Logger.getInstance(ClassicTerminalHost.class);

    private final ShellTerminalWidget widget;
    private final @Nullable Content content;

    public ClassicTerminalHost(ShellTerminalWidget widget, @Nullable Content content) {
        this.widget = widget;
        this.content = content;
    }

    public ShellTerminalWidget widget() {
        return widget;
    }

    @Override
    public JComponent getComponent() {
        return widget.getComponent();
    }

    @Override
    public @Nullable Content getContent() {
        return content;
    }

    @Override
    public void sendBytes(byte[] payload) {
        try {
            com.jediterm.terminal.TerminalOutputStream out = widget.getTerminalPanel().getTerminalOutputStream();
            if (out != null) out.sendBytes(payload, false);
        } catch (Throwable t) {
            LOG.debug("classic terminal sendBytes failed", t);
        }
    }

    @Override
    public void sendText(String text) {
        if (text == null) return;
        try {
            com.jediterm.terminal.TerminalOutputStream out = widget.getTerminalPanel().getTerminalOutputStream();
            if (out != null) out.sendString(text, false);
        } catch (Throwable t) {
            LOG.debug("classic terminal sendText failed", t);
        }
    }

    @Override
    public @Nullable String getText() {
        try {
            return widget.getText();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public boolean isAlternateScreen() {
        try {
            com.jediterm.terminal.model.TerminalTextBuffer buf = widget.getTerminalTextBuffer();
            return buf != null && buf.isUsingAlternateBuffer();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public byte[] encodeKey(int keyCode) {
        try {
            com.jediterm.terminal.Terminal terminal = widget.getTerminal();
            return terminal == null ? null : terminal.getCodeForKey(keyCode, 0);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void addKeyHook(KeyHook hook) {
        try {
            widget.getTerminalPanel().addPreKeyEventHandler(e -> {
                if (hook.handle(e)) e.consume();
            });
        } catch (Throwable t) {
            LOG.warn("Could not install key hook on the classic terminal", t);
        }
    }

    @Override
    public void installWheelScroll() {
        try {
            com.intellij.terminal.JBTerminalPanel panel = widget.getTerminalPanel();
            MouseWheelListener[] existing = panel.getMouseWheelListeners();
            for (MouseWheelListener l : existing) panel.removeMouseWheelListener(l);
            panel.addMouseWheelListener(e -> {
                boolean altBuffer = isAlternateScreen();
                int rotation = e.getWheelRotation();
                boolean shouldIntercept = altBuffer
                        && !e.isControlDown() && !e.isMetaDown() && !e.isAltDown()
                        && rotation != 0;
                if (!shouldIntercept) {
                    for (MouseWheelListener l : existing) l.mouseWheelMoved(e);
                    return;
                }
                boolean up = rotation < 0;
                e.consume();
                if (e.isShiftDown() || e.getScrollType() == MouseWheelEvent.WHEEL_BLOCK_SCROLL) {
                    int pages = Math.min(Math.abs(rotation), 5);
                    OpenCodeTerminalScrollSupport.send(
                            this,
                            up ? OpenCodeTerminalScrollSupport.Scroll.PAGE_UP
                                    : OpenCodeTerminalScrollSupport.Scroll.PAGE_DOWN,
                            pages);
                } else {
                    int units = Math.abs(e.getUnitsToScroll());
                    if (units == 0) units = Math.abs(rotation) * 3;
                    int lines = Math.max(1, Math.min(units, 15));
                    OpenCodeTerminalScrollSupport.send(
                            this,
                            up ? OpenCodeTerminalScrollSupport.Scroll.LINE_UP
                                    : OpenCodeTerminalScrollSupport.Scroll.LINE_DOWN,
                            lines);
                }
            });
        } catch (Throwable t) {
            LOG.warn("Could not install wheel scroll on the classic terminal", t);
        }
    }

    @Override
    public @Nullable ProcessHandle getProcessHandle() {
        try {
            com.jediterm.terminal.ProcessTtyConnector connector = widget.getProcessTtyConnector();
            Process p = connector == null ? null : connector.getProcess();
            return p == null ? null : p.toHandle();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void close() {
        try {
            widget.dispose();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void dispose() {
        close();
    }
}
