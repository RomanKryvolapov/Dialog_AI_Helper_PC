package ui

import javafx.geometry.Insets
import javafx.scene.Node
import javafx.scene.Scene
import javafx.scene.control.Label
import javafx.scene.control.ScrollPane
import javafx.scene.input.MouseEvent
import javafx.scene.layout.Background
import javafx.scene.layout.BackgroundFill
import javafx.scene.layout.Border
import javafx.scene.layout.BorderStroke
import javafx.scene.layout.BorderStrokeStyle
import javafx.scene.layout.BorderWidths
import javafx.scene.layout.CornerRadii
import javafx.scene.layout.VBox
import javafx.scene.paint.Color
import javafx.scene.text.Font
import javafx.scene.text.FontWeight
import javafx.scene.text.Text
import javafx.scene.text.TextFlow
import javafx.stage.Screen
import javafx.stage.Stage
import javafx.stage.StageStyle
import models.domain.DialogItem
import models.domain.PanelContent
import models.domain.WindowSettings
import utils.WindowsDesktop
import utils.splitCodeBlocks

/**
 * A small window above all others, for when the main window is out of the way: the newest question and its answer,
 * the newest phrases of the dialog with their translation, or both ([PanelContent]). It can be dragged anywhere and
 * stays where it was put, across restarts ([onMoved]); a click without a drag opens the main window. It keeps its
 * bottom edge where it was put, growing upwards as the text gets longer. Touched on the FX thread only.
 */
class FloatingPanel(
    private val onClicked: () -> Unit,
    private val onMoved: (x: Double, bottom: Double) -> Unit,
    /** Whether clicks pass through it to the program under it: the window's state, which the panel follows. */
    private val clickThrough: () -> Boolean,
) {

    private companion object {
        const val TITLE = "Dialog Application panel"
        /** The text's height before it scrolls, at [BASE_FONT_SIZE]; it grows with the text size. */
        const val MAX_TEXT_HEIGHT = 360.0
        const val BASE_FONT_SIZE = 15.0
        const val SCREEN_MARGIN = 24.0
        const val CODE_FONT = "Consolas"
        /** A press that moved less than this is a click, not a drag. */
        const val CLICK_SLOP = 4.0
        const val SOLID_BACKGROUND = "#1E1F22"
        /** Over a blur the background only tints it, so that what is behind still shows. */
        val BLURRED_BACKGROUND: Color = Color.web(SOLID_BACKGROUND, 0.35)
        const val BLUR_TINT = 0x991E1F22.toInt()
    }

    private var settings = WindowSettings()
    private var latest: QuestionsTab.Latest? = null
    private var rows: List<DialogItem> = emptyList()
    /** The answer last laid out, so that a new one is shown from its top and an old one keeps where it was read. */
    private var shownAnswerSerial: Long? = null
    /** The blur was turned on at some point: until then there is nothing to turn off. */
    private var blurApplied = false

    private val body = VBox(10.0).apply { padding = Insets(0.0, 4.0, 0.0, 0.0) }

    private val scroll = ScrollPane(body).apply {
        isFitToWidth = true
        hbarPolicy = ScrollPane.ScrollBarPolicy.NEVER
        style = "-fx-background: transparent; -fx-background-color: transparent;"
    }

    private val root = VBox(scroll).apply {
        padding = Insets(12.0, 14.0, 12.0, 14.0)
        border = Border(BorderStroke(Color.web("#4A4D55"), BorderStrokeStyle.SOLID, CornerRadii(10.0), BorderWidths(1.0)))
    }

    private val stage = Stage(StageStyle.TRANSPARENT).apply {
        title = TITLE
        isAlwaysOnTop = true
        scene = Scene(root).apply { fill = Color.TRANSPARENT }
    }

    /** Where the panel's bottom edge sits; null until it is first shown. */
    private var bottom: Double? = null
    /** In the corner it was put in by default, not dragged: it keeps its right edge there whatever its width. */
    private var cornered = false

    init {
        var pressX = 0.0
        var pressY = 0.0
        var dragged = false
        root.addEventHandler(MouseEvent.MOUSE_PRESSED) { e ->
            pressX = e.screenX - stage.x
            pressY = e.screenY - stage.y
            dragged = false
        }
        root.addEventHandler(MouseEvent.MOUSE_DRAGGED) { e ->
            val x = e.screenX - pressX
            val y = e.screenY - pressY
            if (!dragged && Math.hypot(x - stage.x, y - stage.y) < CLICK_SLOP) return@addEventHandler
            dragged = true
            cornered = false
            stage.x = x
            stage.y = y
            bottom = y + stage.height
        }
        root.addEventHandler(MouseEvent.MOUSE_RELEASED) {
            if (dragged) bottom?.let { onMoved(stage.x, it) } else onClicked()
        }
        stage.heightProperty().addListener { _, _, height -> bottom?.let { stage.y = it - height.toDouble() } }
        // A window's width is known only once it has been laid out, after it was first placed.
        stage.widthProperty().addListener { _, _, _ -> if (stage.isShowing) keepOnScreen() }
    }

    /** The newest question and answer; null: none yet. */
    fun showAnswer(latest: QuestionsTab.Latest?) {
        this.latest = latest
        if (settings.panelContent != PanelContent.DIALOG) rebuild()
    }

    /** The dialog's rows, oldest first. */
    fun showRows(rows: List<DialogItem>) {
        this.rows = rows
        if (settings.panelContent != PanelContent.ANSWER) rebuild()
    }

    /**
     * What the panel shows and how. Its saved position applies when it is first shown; after that it stays where it
     * was dragged, unless the position is cleared, which sends it back to the corner at once.
     */
    fun configure(new: WindowSettings) {
        val old = settings
        settings = new
        stage.opacity = new.panelOpacityPercent / 100.0
        root.background = Background(
            BackgroundFill(if (new.panelBlur) BLURRED_BACKGROUND else Color.web(SOLID_BACKGROUND), CornerRadii(10.0), Insets.EMPTY),
        )
        if (new.panelBlur != old.panelBlur && stage.isShowing) applyBlur()
        rebuild()
        if (old.panelX != null && new.panelX == null) {
            bottom = null
            if (stage.isShowing) place()
        }
    }

    /** Follows [clickThrough] after it changed. */
    fun applyClickThrough() {
        if (stage.isShowing) WindowsDesktop.findWindow(TITLE)?.let { WindowsDesktop.setClickThrough(it, clickThrough()) }
    }

    fun setShown(shown: Boolean) {
        if (shown == stage.isShowing) return
        if (!shown) {
            stage.hide()
            return
        }
        stage.show()
        // Laid out only now, while it is shown, so that the scroll position is worked out from real sizes.
        rebuild()
        if (bottom == null) place() else keepOnScreen()
        val window = WindowsDesktop.findWindow(TITLE)
        // A window without a frame still gets a taskbar button of its own, which the panel never needs. Windows
        // forgets this, the blur and the passing of clicks when the window is hidden.
        window?.let { WindowsDesktop.setOffTaskbar(it, true) }
        applyBlur()
        if (clickThrough()) window?.let { WindowsDesktop.setClickThrough(it, true) }
    }

    /** Where the user last put it, while some of it is still on a screen; the bottom right corner otherwise. */
    private fun place() {
        val x = settings.panelX
        val savedBottom = settings.panelBottom
        val onScreen = x != null && savedBottom != null &&
            Screen.getScreensForRectangle(x, savedBottom - stage.height, stage.width, stage.height).isNotEmpty()
        cornered = !onScreen
        if (onScreen) {
            stage.x = x!!
            bottom = savedBottom
        } else {
            bottom = Screen.getPrimary().visualBounds.maxY - SCREEN_MARGIN
        }
        stage.y = bottom!! - stage.height
        keepOnScreen()
    }

    /**
     * Keeps a cornered panel's right edge in the corner, and pulls any panel wholly onto the screen it is on: a
     * monitor taken away, or the panel grown wider than the room to its right, would otherwise leave part of it out
     * of reach.
     */
    private fun keepOnScreen() {
        val bottom = bottom ?: return
        if (cornered) stage.x = Screen.getPrimary().visualBounds.maxX - stage.width - SCREEN_MARGIN
        val screen = (Screen.getScreensForRectangle(stage.x, stage.y, stage.width, stage.height).firstOrNull() ?: Screen.getPrimary())
            .visualBounds
        val x = stage.x.coerceIn(screen.minX, (screen.maxX - stage.width).coerceAtLeast(screen.minX))
        val newBottom = bottom.coerceIn((screen.minY + stage.height).coerceAtMost(screen.maxY), screen.maxY)
        if (x == stage.x && newBottom == bottom) return
        stage.x = x
        this.bottom = newBottom
        stage.y = newBottom - stage.height
    }

    private fun applyBlur() {
        if (!settings.panelBlur && !blurApplied) return
        WindowsDesktop.findWindow(TITLE)?.let { WindowsDesktop.setBlurBehind(it, settings.panelBlur, BLUR_TINT) }
        blurApplied = true
    }

    /** Lays the text out again; a hidden panel waits until it is shown. */
    private fun rebuild() {
        if (!stage.isShowing) return
        val size = settings.panelTextSize.toDouble()
        val width = settings.panelWidth.toDouble()
        root.prefWidth = width
        root.maxWidth = width
        scroll.maxHeight = MAX_TEXT_HEIGHT * size / BASE_FONT_SIZE
        val content = settings.panelContent
        // What fits without scrolling is followed as it grows, as is a view scrolled to its end.
        val oldRoom = body.height - scroll.viewportBounds.height
        val wasAtBottom = oldRoom <= 0.0 || scroll.vvalue >= scroll.vmax - 0.01
        val readAtPixels = scroll.vvalue * oldRoom.coerceAtLeast(0.0)
        val showsAnswer = content != PanelContent.DIALOG
        val newAnswer = showsAnswer && latest?.serial != shownAnswerSerial
        val parts = mutableListOf<Node>()
        if (content != PanelContent.ANSWER) parts += dialogNodes(size, width)
        val answer = if (showsAnswer) answerNode(size, width).also { parts += it } else null
        body.children.setAll(parts)
        shownAnswerSerial = if (showsAnswer) latest?.serial else null
        if (stage.isShowing) {
            stage.sizeToScene()
            keepOnScreen()
        }
        scroll.applyCss()
        scroll.layout()
        // A new answer reads from its top; the dialog follows its newest phrase while it is followed; otherwise the
        // text stays where it was being read as it grows.
        val room = body.height - scroll.viewportBounds.height
        scroll.vvalue = when {
            room <= 0.0 -> 0.0
            newAnswer && answer != null -> (answer.boundsInParent.minY / room).coerceIn(0.0, 1.0)
            content == PanelContent.DIALOG && wasAtBottom -> 1.0
            // The same pixels, not the same fraction: text added above or below does not move what is being read.
            else -> (readAtPixels / room).coerceIn(0.0, 1.0)
        }
    }

    private fun dialogNodes(size: Double, width: Double): List<Node> {
        val shown = rows.takeLast(settings.panelPhrases)
        if (shown.isEmpty()) return listOf(label("No phrases yet", size - 1, "#9A9A9A", width))
        return shown.map { row ->
            VBox(
                2.0,
                label(row.originalMessage, size - 1, "#A8A8A8", width),
                label(row.messageFromAi, size, "#F0F0F0", width).apply {
                    isVisible = row.messageFromAi.isNotEmpty()
                    isManaged = isVisible
                },
            )
        }
    }

    private fun answerNode(size: Double, width: Double): Node {
        val latest = latest ?: return label("No answers yet", size, "#C8C8C8", width, bold = true)
        val answer = TextFlow().apply {
            maxWidth = width - 48
            lineSpacing = 2.0
            children.setAll(
                splitCodeBlocks(latest.answer).flatMap { part ->
                    val text = Text(if (part.code) part.text else part.text.replace("`", "")).apply {
                        fill = Color.web(if (part.code) "#D4D4D4" else "#F0F0F0")
                        font = if (part.code) Font.font(CODE_FONT, size - 1) else Font.font(size)
                    }
                    listOf(text, Text("\n"))
                }.dropLast(1),
            )
        }
        return VBox(8.0, label(latest.question, size, "#C8C8C8", width, bold = true), answer)
    }

    private fun label(text: String, size: Double, colour: String, width: Double, bold: Boolean = false) = Label(text).apply {
        isWrapText = true
        font = Font.font(null, if (bold) FontWeight.BOLD else FontWeight.NORMAL, size)
        textFill = Color.web(colour)
        maxWidth = width - 32
    }
}
