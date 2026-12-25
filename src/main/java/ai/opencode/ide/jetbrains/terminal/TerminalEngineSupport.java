package ai.opencode.ide.jetbrains.terminal;

import ai.opencode.ide.jetbrains.OpenCodePlugin;
import org.jetbrains.annotations.Nullable;

/**
 * Feature detection for the terminal engine shipped by the IDE.
 *
 * <p>IntelliJ Platform 2026.3 made the editor-based <em>reworked terminal</em>
 * the default engine and deprecated the classic JediTerm entry points. The
 * plugin still supports 2024.3+ (sinceBuild 243), where the reworked classes do
 * not exist at all, so detection happens by class name and the reworked host
 * is reached by reflection.</p>
 */
public final class TerminalEngineSupport {

    public static final String REWORKED_TABS_MANAGER =
            "com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager";

    private static final boolean REWORKED_AVAILABLE = classPresent(REWORKED_TABS_MANAGER);

    private TerminalEngineSupport() {
    }

    /**
     * True when the IDE ships the reworked terminal API
     * ({@code com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager}).
     */
    public static boolean isReworkedTerminalAvailable() {
        return REWORKED_AVAILABLE;
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name, false, TerminalEngineSupport.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** URL-safe description of the active engine for logs and status text. */
    public static String describe() {
        return REWORKED_AVAILABLE ? "reworked" : "classic";
    }

    @Nullable
    public static String pluginVersion() {
        return OpenCodePlugin.VERSION;
    }
}
