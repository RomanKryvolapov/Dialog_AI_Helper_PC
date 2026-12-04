package models.domain

/** Settings → System: how the window shows itself on the desktop, and how it gets out of the way. */
data class WindowSettings(
    /** The minimise button hides the window to its icon in the notification area, instead of the taskbar. */
    val minimizeToTray: Boolean = false,
    /** The close button hides the window to its icon in the notification area; Exit in the icon's menu quits. */
    val closeToTray: Boolean = false,
    /** No taskbar button and no Alt+Tab entry, even while the window is shown; minimising then hides it. */
    val hideFromTaskbar: Boolean = false,
    /**
     * The key combination of each action, working from any program, as [utils.Hotkey.parse] reads it; blank: none.
     * Every action has an entry.
     */
    val hotkeys: Map<HotkeyAction, String> = HotkeyAction.entries.associateWith { it.defaultKeys },
    /** A small window on top of the others with the latest question and its answer, or the dialog, or both. */
    val floatingPanel: FloatingPanelMode = FloatingPanelMode.OFF,
    /** One of [OPACITY_PERCENTS]. */
    val panelOpacityPercent: Int = 90,
    val panelContent: PanelContent = PanelContent.ANSWER,
    /** One of [PANEL_PHRASE_COUNTS]: how many of the newest phrases the panel shows of the dialog. */
    val panelPhrases: Int = 3,
    /** One of [PANEL_TEXT_SIZES], in points. */
    val panelTextSize: Int = 15,
    /** One of [PANEL_WIDTHS], in pixels at 100% display scaling. */
    val panelWidth: Int = 480,
    /** What is behind the panel shows through it blurred, so the panel's text stays readable over a moving picture. */
    val panelBlur: Boolean = false,
    /** Where the user put the panel: its left edge and its bottom edge (it grows upwards). Null: never moved. */
    val panelX: Double? = null,
    val panelBottom: Double? = null,
    /** The main window stays above other programs' windows, a video call's included. */
    val alwaysOnTop: Boolean = false,
    /** One of [OPACITY_PERCENTS]: how opaque the main window is. */
    val windowOpacityPercent: Int = 100,
    /** While the main window is the active one it is fully opaque; [windowOpacityPercent] applies once another program is. */
    val opaqueWhileActive: Boolean = true,
    /** The notification-area icon is marked when an answer arrives while the window is hidden. */
    val newAnswerSignal: Boolean = true,
) {
    companion object {
        val OPACITY_PERCENTS: List<Int> = (30..100 step 10).toList()
        val PANEL_PHRASE_COUNTS: List<Int> = (1..8).toList()
        val PANEL_TEXT_SIZES: List<Int> = listOf(12, 13, 14, 15, 16, 18, 20, 22, 24)
        val PANEL_WIDTHS: List<Int> = (320..960 step 80).toList()
    }

    /** How opaque the main window is drawn, while this app is the active one or not. */
    fun windowOpacity(appActive: Boolean): Double =
        if (opaqueWhileActive && appActive) 1.0 else windowOpacityPercent / 100.0
}

/** What the floating panel shows. */
enum class PanelContent(val title: String) {
    ANSWER("The newest question and answer"),
    DIALOG("The newest phrases and their translation"),
    BOTH("Both"),
}

/** What a global hotkey does (Settings → System), with the combination it has until the user changes it. */
enum class HotkeyAction(val title: String, val defaultKeys: String) {
    WINDOW("Hide and show the window", "Ctrl+Alt+H"),
    DIALOG("Start and stop the dialog", "Ctrl+Alt+S"),
    ANSWER_NOW("Answer now", "Ctrl+Alt+A"),
    CLEAR_ANSWERS("Clear answers", ""),
    PANEL("Hide and show the floating panel", "Ctrl+Alt+P"),
    COPY_ANSWER("Copy the latest answer", "Ctrl+Alt+C"),
    KEEP_ON_TOP("Keep the window on top, or not", "Ctrl+Alt+T"),
    CLICK_THROUGH("Clicks through the window, or not", "Ctrl+Alt+K"),
}

enum class FloatingPanelMode(val title: String) {
    OFF("Off"),
    WHEN_HIDDEN("While the window is hidden"),
    ALWAYS("Always"),
}

/** Only the values the user changed; the panel mode by its name. */
data class WindowSettingsNullable(
    val minimizeToTray: Boolean? = null,
    val closeToTray: Boolean? = null,
    val hideFromTaskbar: Boolean? = null,
    /** Only the actions whose combination the user changed, by the action's name. */
    val hotkeys: Map<String, String>? = null,
    val floatingPanel: String? = null,
    val panelOpacityPercent: Int? = null,
    /** By the content's name. */
    val panelContent: String? = null,
    val panelPhrases: Int? = null,
    val panelTextSize: Int? = null,
    val panelWidth: Int? = null,
    val panelBlur: Boolean? = null,
    val panelX: Double? = null,
    val panelBottom: Double? = null,
    val alwaysOnTop: Boolean? = null,
    val windowOpacityPercent: Int? = null,
    val opaqueWhileActive: Boolean? = null,
    val newAnswerSignal: Boolean? = null,
)
