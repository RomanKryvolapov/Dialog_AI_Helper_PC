package ui

import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.collections.ListChangeListener
import javafx.stage.Window
import java.util.Collections
import java.util.WeakHashMap
import javafx.stage.Stage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import mainThreadScope
import models.domain.FloatingPanelMode
import models.domain.WindowSettings
import org.slf4j.LoggerFactory
import repository.PreferencesRepository
import javafx.scene.input.Clipboard
import javafx.scene.input.ClipboardContent
import models.domain.HotkeyAction
import utils.GlobalHotkeys
import utils.QuestionsAssistant
import utils.Hotkey
import utils.WindowsDesktop
import kotlinx.coroutines.flow.StateFlow
import kotlin.system.exitProcess

/**
 * How the main window shows itself on the desktop and gets out of the way (Settings → System): the icon in the
 * notification area, minimising and closing to it, the global hotkeys, staying off the taskbar and Alt+Tab, the
 * floating panel and the new-answer mark. "Hidden" means not shown or minimised; touched on the FX thread only.
 */
class WindowPresence(
    private val preferences: PreferencesRepository,
    private val messagesTab: MessagesTab,
    private val questionsTab: QuestionsTab,
    private val questionsAssistant: QuestionsAssistant,
) {

    private companion object {
        const val ROWS_SAMPLE_MILLIS = 150L
    }

    private val log = LoggerFactory.getLogger("WindowPresence")

    private lateinit var stage: Stage
    private var tray: AppTray? = null
    private val hotkeys = GlobalHotkeys<HotkeyAction> { action -> Platform.runLater { onHotkey(action) } }
    private val panel = FloatingPanel(
        onClicked = { showWindow() },
        onMoved = { x, bottom -> saveWindow { it.copy(panelX = x, panelBottom = bottom) } },
        clickThrough = { clickThrough },
    )
    private var settings: WindowSettings = preferences.getAppInfo().window
    /** An answer came while the window was hidden, and it has not been shown since. */
    private var unseenAnswer = false
    private var lastSerial = 0L
    /** Set by the panel's hotkey: shown or hidden whatever its setting says, until that setting changes. */
    private var panelOverride: Boolean? = null
    /** Clicks pass through the window and the panel to the program under them; for this run only, so it never starts so. */
    private var clickThrough = false

    /** The hotkeys that could not be registered, and why: for Settings → System. */
    val hotkeyProblems: StateFlow<Map<HotkeyAction, String>> get() = hotkeys.problems

    /** Takes over [stage] once it is shown. */
    fun attach(stage: Stage) {
        this.stage = stage
        // Hiding the window to the tray must not end the app, as hiding the last window otherwise does.
        Platform.setImplicitExit(false)
        tray = AppTray.create(
            onToggleWindow = { Platform.runLater { toggleWindow() } },
            onToggleDialog = { Platform.runLater { messagesTab.toggleDialog() } },
            onToggleClickThrough = { Platform.runLater { toggleClickThrough() } },
            onExit = { Platform.runLater { exit() } },
        )
        stage.setOnCloseRequest { event ->
            if (settings.closeToTray && tray != null) {
                event.consume()
                stage.hide()
            } else {
                exit()
            }
        }
        stage.iconifiedProperty().addListener { _, _, iconified ->
            // Owned by the hidden window, a minimised window would sink to a stub above the taskbar: it is hidden.
            if (iconified && ((settings.minimizeToTray && tray != null) || settings.hideFromTaskbar)) {
                stage.hide()
                stage.isIconified = false
            }
            refresh()
        }
        // The app is active while any of its windows has the focus: the panel, a message box. Focus passing from one
        // to another is seen as one losing it before the other gets it, so the check waits for both.
        // A window shown again joins the list again: each is listened to once.
        val focusListener = ChangeListener<Boolean> { _, _, _ -> Platform.runLater { applyOpacity() } }
        val listened = Collections.newSetFromMap(WeakHashMap<Window, Boolean>())
        fun listen(window: Window) {
            if (listened.add(window)) window.focusedProperty().addListener(focusListener)
        }
        Window.getWindows().forEach(::listen)
        Window.getWindows().addListener(ListChangeListener { change ->
            while (change.next()) change.addedSubList.forEach(::listen)
        })
        stage.showingProperty().addListener { _, _, showing ->
            if (showing) {
                applyTaskbar()
                applyClickThrough()
            }
            refresh()
        }
        apply(settings, first = true)
        mainThreadScope.launch {
            preferences.appInfoFlow.map { it.window }.distinctUntilChanged().collect { apply(it, first = false) }
        }
        mainThreadScope.launch { messagesTab.dialogRunning.collect { refresh() } }
        // A streamed translation changes its row with every word: the panel is laid out again a few times a second at most.
        mainThreadScope.launch { messagesTab.rows.sample(ROWS_SAMPLE_MILLIS).collect { panel.showRows(it) } }
        mainThreadScope.launch {
            questionsTab.latest.collect { latest ->
                panel.showAnswer(latest)
                if (latest != null && latest.serial != lastSerial && isHidden() && settings.newAnswerSignal) unseenAnswer = true
                lastSerial = latest?.serial ?: 0L
                refresh()
            }
        }
    }

    private fun apply(new: WindowSettings, first: Boolean) {
        val old = settings
        settings = new
        if (first || new.hotkeys != old.hotkeys) {
            hotkeys.register(
                new.hotkeys.filterValues { it.isNotBlank() }.mapNotNull { (action, keys) ->
                    val parsed = Hotkey.parse(keys)
                    if (parsed == null) log.warn("Not a hotkey this app can register: $keys")
                    parsed?.let { action to it }
                }.toMap(),
            )
        }
        if (new.floatingPanel != old.floatingPanel) panelOverride = null
        if (first || new.hideFromTaskbar != old.hideFromTaskbar) applyTaskbar()
        if (!new.newAnswerSignal) unseenAnswer = false
        panel.configure(new)
        stage.isAlwaysOnTop = new.alwaysOnTop
        applyOpacity()
        refresh()
    }

    private fun saveWindow(change: (WindowSettings) -> WindowSettings) {
        preferences.saveAppInfo(preferences.getAppInfo().let { it.copy(window = change(it.window)) })
    }

    /** A window clicks pass through cannot be worked in, so it is drawn as when another program is active. */
    private fun applyOpacity() {
        val appActive = Window.getWindows().any { it.isFocused } && !clickThrough
        stage.opacity = settings.windowOpacity(appActive)
        // JavaFX stops the window being layered once it is fully opaque again, and only a layered one passes clicks.
        if (clickThrough) applyClickThrough()
    }

    private fun applyTaskbar() {
        if (!stage.isShowing) return
        val focused = stage.isFocused
        WindowsDesktop.findWindow(stage.title)?.let { WindowsDesktop.setOffTaskbar(it, settings.hideFromTaskbar) }
        // Shown again without the focus, it would no longer be the window the user is working in.
        if (focused) {
            stage.toFront()
            stage.requestFocus()
        }
    }

    private fun toggleClickThrough() {
        clickThrough = !clickThrough
        applyClickThrough()
        panel.applyClickThrough()
        applyOpacity()
        refresh()
    }

    private fun applyClickThrough() {
        if (!stage.isShowing) return
        WindowsDesktop.findWindow(stage.title)?.let { WindowsDesktop.setClickThrough(it, clickThrough) }
    }

    private fun isHidden(): Boolean = !stage.isShowing || stage.isIconified

    private fun onHotkey(action: HotkeyAction) {
        when (action) {
            // Shows a hidden window or one behind others; hides the one in front.
            // A window kept on top is in front without the focus: it is hidden too.
            HotkeyAction.WINDOW -> if (isHidden() || !(stage.isFocused || settings.alwaysOnTop)) showWindow() else stage.hide()
            HotkeyAction.DIALOG -> messagesTab.toggleDialog()
            // As the button: only while a dialog is listened to.
            HotkeyAction.ANSWER_NOW -> if (messagesTab.dialogRunning.value) questionsAssistant.answerNow()
            HotkeyAction.CLEAR_ANSWERS -> questionsAssistant.clear()
            HotkeyAction.PANEL -> {
                panelOverride = !panelWanted()
                refresh()
            }
            HotkeyAction.COPY_ANSWER -> questionsTab.latest.value?.let { latest ->
                Clipboard.getSystemClipboard().setContent(ClipboardContent().apply { putString(latest.answer) })
            }
            HotkeyAction.KEEP_ON_TOP -> saveWindow { it.copy(alwaysOnTop = !it.alwaysOnTop) }
            HotkeyAction.CLICK_THROUGH -> toggleClickThrough()
        }
    }

    private fun panelWanted(): Boolean = panelOverride ?: when (settings.floatingPanel) {
        FloatingPanelMode.OFF -> false
        FloatingPanelMode.WHEN_HIDDEN -> isHidden()
        FloatingPanelMode.ALWAYS -> true
    }

    private fun toggleWindow() {
        if (isHidden()) showWindow() else stage.hide()
    }

    private fun showWindow() {
        stage.show()
        stage.isIconified = false
        stage.toFront()
        stage.requestFocus()
    }

    /** The tray icon and the panel follow the window, the dialog and the settings. */
    private fun refresh() {
        val hidden = isHidden()
        if (!hidden) unseenAnswer = false
        tray?.show(
            AppTray.State(
                windowShown = !hidden,
                listening = messagesTab.dialogRunning.value,
                unseenAnswer = unseenAnswer,
                clickThrough = clickThrough,
            ),
        )
        panel.setShown(panelWanted())
    }

    /** Quits: the hotkeys and the tray icon go first, or AWT's thread would keep the process alive. */
    fun exit() {
        hotkeys.stop()
        tray?.remove()
        Platform.exit()
        exitProcess(0)
    }
}
