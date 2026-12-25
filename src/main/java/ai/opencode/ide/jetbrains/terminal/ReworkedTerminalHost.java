package ai.opencode.ide.jetbrains.terminal;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.ui.content.Content;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

/**
 * Reworked (editor-based) terminal host, used on IDEs that ship
 * {@code com.intellij.terminal.frontend.*} (IntelliJ Platform 2026.3+ where it
 * is the default engine).
 *
 * <p>The plugin still compiles against 2025.2.4, where these classes do not
 * exist, so every call is made through cached reflection handles. The host
 * creates a tab with {@code shouldAddToToolWindow(false)} and returns the
 * tab's own {@link Content}; the OpenCode tool window attaches that content to
 * its own {@code ContentManager}, so the global Terminal tool window is never
 * touched.</p>
 */
public final class ReworkedTerminalHost implements TerminalHost {

    private static final Logger LOG = Logger.getInstance(ReworkedTerminalHost.class);

    private static final String MGR_CLASS =
            "com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager";
    private static final String BUILDER_CLASS =
            "com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabBuilder";
    private static final String TAB_CLASS =
            "com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTab";
    private static final String VIEW_CLASS =
            "com.intellij.terminal.frontend.view.TerminalView";
    private static final String LISTENER_CLASS =
            "com.intellij.terminal.frontend.view.TerminalKeyEventsListener";
    private static final String KEY_EVENT_CLASS =
            "com.intellij.terminal.frontend.view.TerminalKeyEvent";
    private static final String PROCESS_TYPE_CLASS =
            "org.jetbrains.plugins.terminal.startup.TerminalProcessType";
    private static final String DEFERRED_CLASS = "kotlinx.coroutines.Deferred";
    private static final String SESSION_CLASS =
            "org.jetbrains.plugins.terminal.session.impl.TerminalSession";

    private final Object tab;
    private final Object view;
    private final Object manager;
    private final Content content;
    private final JComponent component;
    private final java.util.Set<javax.swing.JScrollPane> wrappedScrollPanes =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private javax.swing.Timer wheelScanTimer;

    private ReworkedTerminalHost(Object tab, Object view, Object manager, Content content, JComponent component) {
        this.tab = tab;
        this.view = view;
        this.manager = manager;
        this.content = content;
        this.component = component;
    }

    /**
     * Create a reworked terminal tab rooted at {@code workingDirectory}.
     *
     * @throws Exception when the reworked API is unavailable or the IDE refuses
     *                   to create the tab; the caller falls back to the classic engine.
     */
    public static ReworkedTerminalHost create(Project project, String workingDirectory) throws Exception {
        ClassLoader cl = ReworkedTerminalHost.class.getClassLoader();

        Class<?> mgr = Class.forName(MGR_CLASS, true, cl);
        Method getInstance = mgr.getMethod("getInstance", Project.class);
        Object manager = getInstance.invoke(null, project);
        if (manager == null) {
            throw new IllegalStateException("TerminalToolWindowTabsManager.getInstance returned null");
        }

        Method createTabBuilder = mgr.getMethod("createTabBuilder");
        Object builder = createTabBuilder.invoke(manager);

        Class<?> builderIface = Class.forName(BUILDER_CLASS, true, cl);
        String wd = workingDirectory == null ? "" : workingDirectory;
        invoke(builderIface, builder, "workingDirectory", String.class, wd);
        invoke(builderIface, builder, "tabName", String.class, "OpenCode");
        invoke(builderIface, builder, "userDefinedName", boolean.class, true);
        invoke(builderIface, builder, "requestFocus", boolean.class, false);
        invoke(builderIface, builder, "shouldAddToToolWindow", boolean.class, false);
        invoke(builderIface, builder, "restoreOnProjectReopen", boolean.class, false);
        invoke(builderIface, builder, "closeOnProcessTermination", boolean.class, false);
        invoke(builderIface, builder, "deferSessionStartUntilUiShown", boolean.class, true);
        // SHELL process type: leave the shell command unset so the IDE launches
        // the user's default shell in the working directory; the plugin then
        // sends the opencode launch command into it (same as the classic path).
        try {
            Class<?> ptype = Class.forName(PROCESS_TYPE_CLASS, true, cl);
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object shell = Enum.valueOf((Class<Enum>) ptype, "SHELL");
            invoke(builderIface, builder, "processType", ptype, shell);
        } catch (Throwable ignored) {
        }

        Method createTab = builderIface.getMethod("createTab");
        Object tab = createTab.invoke(builder);

        Class<?> tabIface = Class.forName(TAB_CLASS, true, cl);
        Object view = tabIface.getMethod("getView").invoke(tab);
        Content content = (Content) tabIface.getMethod("getContent").invoke(tab);
        Object comp = Class.forName(VIEW_CLASS, true, cl).getMethod("getComponent").invoke(view);
        if (!(comp instanceof JComponent)) {
            throw new IllegalStateException("Reworked terminal view has no JComponent component");
        }
        if (content == null) {
            throw new IllegalStateException("Reworked terminal tab has no Content");
        }
        return new ReworkedTerminalHost(tab, view, manager, content, (JComponent) comp);
    }

    private static Object invoke(Class<?> iface, Object target, String name, Class<?> paramType, Object value) throws Exception {
        Method m = iface.getMethod(name, paramType);
        return m.invoke(target, value);
    }

    @Override
    public JComponent getComponent() {
        return component;
    }

    @Override
    public @Nullable Content getContent() {
        return content;
    }

    @Override
    public void sendBytes(byte[] payload) {
        if (payload == null || payload.length == 0) return;
        // Control sequences used by the TUI (ESC, BEL, Ctrl+letter, PageUp/Down)
        // are 7-bit ASCII, so ISO-8859-1 round-trips them byte-for-byte through
        // sendText without touching the sanitizer.
        boolean ascii = true;
        for (byte b : payload) {
            if ((b & 0x80) != 0) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            sendText(new String(payload, java.nio.charset.StandardCharsets.ISO_8859_1));
            return;
        }
        // Non-ASCII bytes: fall back to a per-byte UTF-8-safe sequence only when
        // needed; TUI scrolling never needs this.
        LOG.debug("reworked terminal sendBytes with non-ASCII payload ignored");
    }

    @Override
    public void sendText(String text) {
        if (text == null || text.isEmpty()) return;
        try {
            Class<?> viewIface = cls(VIEW_CLASS);
            viewIface.getMethod("sendText", String.class).invoke(view, text);
        } catch (Throwable t) {
            LOG.debug("reworked terminal sendText failed", t);
        }
    }

    private static Class<?> cls(String name) throws ClassNotFoundException {
        return Class.forName(name, true, ReworkedTerminalHost.class.getClassLoader());
    }

    private Object call(Object target, Class<?> iface, String name) throws Exception {
        return iface.getMethod(name).invoke(target);
    }

    @Override
    public @Nullable String getText() {
        try {
            Class<?> viewIface = cls(VIEW_CLASS);
            Class<?> modelsIface = cls("org.jetbrains.plugins.terminal.view.TerminalOutputModelsSet");
            Class<?> flowIface = cls("kotlinx.coroutines.flow.StateFlow");
            Class<?> modelIface = cls("org.jetbrains.plugins.terminal.view.TerminalOutputModel");

            Object models = call(view, viewIface, "getOutputModels");
            Object activeFlow = modelsIface.getMethod("getActive").invoke(models);
            Object model = flowIface.getMethod("getValue").invoke(activeFlow);
            if (model == null) return null;
            Object start = call(model, modelIface, "getStartOffset");
            Object end = call(model, modelIface, "getEndOffset");
            Class<?> offsetIface = cls("org.jetbrains.plugins.terminal.view.TerminalOffset");
            Object text = modelIface.getMethod("getText", offsetIface, offsetIface)
                    .invoke(model, start, end);
            return text == null ? null : text.toString();
        } catch (Throwable t) {
            LOG.debug("reworked terminal getText failed", t);
            return null;
        }
    }

    @Override
    public boolean isAlternateScreen() {
        try {
            Class<?> impl = cls("com.intellij.terminal.frontend.view.impl.TerminalViewImpl");
            Object r = impl.getMethod("isAlternateScreenBuffer").invoke(view);
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> viewIface = cls(VIEW_CLASS);
            Class<?> modelsIface = cls("org.jetbrains.plugins.terminal.view.TerminalOutputModelsSet");
            Class<?> flowIface = cls("kotlinx.coroutines.flow.StateFlow");
            Object models = call(view, viewIface, "getOutputModels");
            Object activeFlow = modelsIface.getMethod("getActive").invoke(models);
            Object active = flowIface.getMethod("getValue").invoke(activeFlow);
            Object alternative = call(models, modelsIface, "getAlternative");
            return active != null && active == alternative;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public byte[] encodeKey(int keyCode) {
        // xterm/VT sequences; the reworked terminal forwards them to the PTY.
        if (keyCode == KeyEvent.VK_PAGE_UP) return new byte[]{0x1b, '[', '5', '~'};
        if (keyCode == KeyEvent.VK_PAGE_DOWN) return new byte[]{0x1b, '[', '6', '~'};
        if (keyCode == KeyEvent.VK_UP) return new byte[]{0x1b, '[', 'A'};
        if (keyCode == KeyEvent.VK_DOWN) return new byte[]{0x1b, '[', 'B'};
        if (keyCode == KeyEvent.VK_HOME) return new byte[]{0x1b, '[', 'H'};
        if (keyCode == KeyEvent.VK_END) return new byte[]{0x1b, '[', 'F'};
        return null;
    }

    @Override
    public void addKeyHook(KeyHook hook) {
        try {
            ClassLoader cl = ReworkedTerminalHost.class.getClassLoader();
            Class<?> listenerIface = cls(LISTENER_CLASS);
            Class<?> keyEventIface = cls(KEY_EVENT_CLASS);
            Method getAwtEvent = keyEventIface.getMethod("getAwtEvent");
            InvocationHandler handler = (proxy, method, args) -> {
                String name = method.getName();
                if ("beforeKeyEvent".equals(name) && args != null && args.length == 1) {
                    try {
                        KeyEvent awt = (KeyEvent) getAwtEvent.invoke(args[0]);
                        return awt != null && hook.handle(awt);
                    } catch (Throwable t) {
                        return false;
                    }
                }
                if ("afterKeyEvent".equals(name)) return null;
                if ("toString".equals(name)) return "OpenCodeKeyHook";
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("equals".equals(name)) return proxy == args[0];
                return null;
            };
            Object listener = Proxy.newProxyInstance(cl, new Class<?>[]{listenerIface}, handler);
            Class<?> viewIface = cls(VIEW_CLASS);
            Method add = viewIface.getMethod("addKeyEventsListener", Disposable.class, listenerIface);
            add.invoke(view, this, listener);
        } catch (Throwable t) {
            LOG.warn("Could not install key hook on the reworked terminal", t);
        }
    }

    @Override
    public void installWheelScroll() {
        // The reworked view is editor based: the terminal lives inside an
        // EditorImpl, whose JScrollPane carries the wheel listener (both for
        // the primary output editor and the lazily created alternate buffer
        // editor). Wrap every JScrollPane found under the view component and
        // keep rescanning for late-created editors while the host lives.
        try {
            wrapScrollPanes(component);
            if (wheelScanTimer == null) {
                wheelScanTimer = new javax.swing.Timer(1500, e -> wrapScrollPanes(component));
                wheelScanTimer.setRepeats(true);
                wheelScanTimer.start();
            }
        } catch (Throwable t) {
            LOG.warn("Could not install wheel scroll on the reworked terminal", t);
        }
    }

    private void wrapScrollPanes(java.awt.Component root) {
        if (root == null) return;
        if (root instanceof javax.swing.JScrollPane) {
            javax.swing.JScrollPane sp = (javax.swing.JScrollPane) root;
            if (wrappedScrollPanes.add(sp)) wrapScrollPane(sp);
        }
        if (root instanceof java.awt.Container) {
            for (java.awt.Component child : ((java.awt.Container) root).getComponents()) {
                wrapScrollPanes(child);
            }
        }
    }

    private void wrapScrollPane(javax.swing.JScrollPane pane) {
        MouseWheelListener[] existing = pane.getMouseWheelListeners();
        for (MouseWheelListener l : existing) pane.removeMouseWheelListener(l);
        pane.addMouseWheelListener(e -> {
            boolean alt = isAlternateScreen();
            int rotation = e.getWheelRotation();
            boolean shouldIntercept = alt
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
    }

    @Override
    public @Nullable ProcessHandle getProcessHandle() {
        try {
            Object deferred = Class.forName(VIEW_CLASS, true, ReworkedTerminalHost.class.getClassLoader())
                    .getMethod("getSessionDeferred").invoke(view);
            if (deferred == null) return null;
            // Deferred is public but its impl class is package-private, so call
            // isCompleted()/getCompleted() through the public interface.
            Class<?> deferredIface = cls(DEFERRED_CLASS);
            Object completed = deferredIface.getMethod("isCompleted").invoke(deferred);
            if (!Boolean.TRUE.equals(completed)) return null;
            if (Boolean.TRUE.equals(deferredIface.getMethod("isCompletedExceptionally").invoke(deferred))) return null;
            Object session = deferredIface.getMethod("getCompleted").invoke(deferred);
            if (session == null) return null;
            Object pid = cls(SESSION_CLASS).getMethod("getProcessId").invoke(session);
            if (!(pid instanceof Long)) return null;
            long id = (Long) pid;
            if (id <= 0) return null;
            return ProcessHandle.of(id).orElse(null);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void close() {
        try {
            if (manager != null && tab != null) {
                mgrCloseTab(manager, tab);
                return;
            }
        } catch (Throwable t) {
            LOG.debug("reworked closeTab failed, falling back to content removal", t);
        }
        dispose();
    }

    private static void mgrCloseTab(Object manager, Object tab) throws Exception {
        ClassLoader cl = ReworkedTerminalHost.class.getClassLoader();
        Class<?> tabIface = Class.forName(TAB_CLASS, true, cl);
        Class<?> mgrIface = Class.forName(MGR_CLASS, true, cl);
        Method closeTab = mgrIface.getMethod("closeTab", tabIface);
        closeTab.invoke(manager, tab);
    }

    @Override
    public void dispose() {
        try {
            if (wheelScanTimer != null) {
                wheelScanTimer.stop();
                wheelScanTimer = null;
            }
            Content c = content;
            if (c.getManager() != null) {
                c.getManager().removeContent(c, true);
            } else {
                c.release();
            }
        } catch (Throwable ignored) {
        }
    }
}
