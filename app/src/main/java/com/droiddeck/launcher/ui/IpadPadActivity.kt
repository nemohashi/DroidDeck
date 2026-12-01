package com.droiddeck.launcher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.DualScreen
import com.droiddeck.launcher.input.IpadKeys
import com.droiddeck.launcher.input.IpadRelay
import com.droiddeck.launcher.input.IpadTextInput
import com.droiddeck.launcher.input.PointerGestures
import com.droiddeck.launcher.input.TouchpadGestures
import kotlin.math.min

/**
 * A touchpad and keyboard for the iPad desktop (the Xvnc display the iPad views), as a screen of its
 * own: on the AYN Thor's bottom screen it leaves the top screen to any app (a video, the desktop
 * session, a game) while the fingers below drive the iPad. Opened from the bottom panel's bar in a
 * desktop session, or from the launcher on whichever screen it is started.
 *
 * The fingers work as on the session's trackpad ([TouchpadGestures]: move, tap to click, two
 * fingers to scroll or right-click, hold and drag); the bar has the keyboard, Send (Ctrl+Enter) and
 * close. Everything goes to the session's ipad-relay ([IpadRelay]), which replays it on the iPad
 * desktop. Text the keyboard composes shows in a line above the pad until it is committed, since
 * the iPad desktop's own input method never sees it.
 *
 * While it is up on a second screen, the session's own bottom panel steps aside there
 * ([DualScreen.setOwnTaken]) and comes back when it closes.
 */
class IpadPadActivity : ComponentActivity() {
    private lateinit var keyboard: PadKeyboard
    private val composing = mutableStateOf("")
    private val keyboardShown = mutableStateOf(false)
    private val reachable = mutableStateOf(true)
    private var heldDisplay = Display.INVALID_DISPLAY
    private val relayListener: () -> Unit = { runOnUiThread { refreshReachable() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        IpadRelay.connect(this)
        keyboard = PadKeyboard(this, onComposing = { composing.value = it }, onShown = { keyboardShown.value = it })
        val surface = PadSurface(this)
        setContent {
            DroidDeckTheme {
                Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
                    val shown = keyboardShown.value
                    BottomScreenBar(BottomBarModel(
                        getString(R.string.ipad_pad), onClose = ::finish, onMenu = null, onSteam = null, onQam = null,
                        extras = listOf(
                            BarExtra(getString(if (shown) R.string.second_hide_keyboard else R.string.second_show_keyboard),
                                icon = R.drawable.ic_bottom_keyboard, active = shown, tag = "ipad-keyboard") { keyboard.toggle() },
                            BarExtra(getString(R.string.desktop_send), vector = Icons.AutoMirrored.Outlined.Send, tag = "ipad-send") {
                                IpadRelay.key("Control_L", true); IpadRelay.tap("Return"); IpadRelay.key("Control_L", false)
                            },
                        ),
                    ))
                    val text = composing.value
                    if (text.isNotEmpty()) Text(
                        text, color = androidx.compose.ui.graphics.Color.White, fontSize = 18.sp,
                        modifier = Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF1C2430))
                            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("ipad-composing"),
                    )
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        AndroidView(factory = { surface }, modifier = Modifier.fillMaxSize())
                        AndroidView(factory = { keyboard }, modifier = Modifier.size(1.dp))
                        if (!reachable.value) Text(
                            getString(R.string.ipad_pad_not_running), color = androidx.compose.ui.graphics.Color(0xFFB8C0CC),
                            fontSize = 15.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.align(Alignment.Center).padding(32.dp).testTag("ipad-not-running"),
                        )
                    }
                }
            }
        }
        window.decorView.setOnApplyWindowInsetsListener { view, insets ->
            keyboard.windowInsets(insets)
            view.onApplyWindowInsets(insets)
        }
    }

    override fun onStart() {
        super.onStart()
        val id = displayId()
        if (id != Display.DEFAULT_DISPLAY && id != Display.INVALID_DISPLAY) {
            heldDisplay = id
            DualScreen.setOwnTaken(id, true)
        }
        IpadRelay.addListener(relayListener)
        IpadRelay.connect(this)
        refreshReachable()
    }

    override fun onStop() {
        IpadRelay.removeListener(relayListener)
        IpadRelay.releaseAll()
        if (heldDisplay != Display.INVALID_DISPLAY) DualScreen.setOwnTaken(heldDisplay, false)
        heldDisplay = Display.INVALID_DISPLAY
        super.onStop()
    }

    private fun refreshReachable() {
        reachable.value = IpadRelay.connected || IpadRelay.available(this)
    }

    @Suppress("DEPRECATION")
    private fun displayId(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.displayId ?: Display.INVALID_DISPLAY
        else windowManager.defaultDisplay.displayId

    /**
     * A keyboard paired with this device: its keys go to the iPad desktop as they are (its own repeat).
     * Not Cmd/Meta: Android keeps a lone Meta press and Meta+letter for its own shortcuts (Meta+P opens
     * the music app), so neither ever reaches an app; the VS Code shortcuts are bound to Alt as well.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyboardKey = event.device?.isVirtual == false &&
            (event.source and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
        val press = event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP
        val sym = if (keyboardKey && !event.isSystem) IpadKeys.sym(event.keyCode) else null
        if (sym != null && press) {
            if (event.repeatCount == 0) {
                IpadRelay.key(sym, event.action == KeyEvent.ACTION_DOWN)
                // Esc leaves Japanese input as well (Anthy's latin mode), as Vim users with a Japanese
                // input method set it up: out of insert mode, j and k move rather than compose.
                if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_UP)
                    IpadRelay.tap(IpadKeys.sym(KeyEvent.KEYCODE_EISU)!!)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/** The pad: the session trackpad's gestures, sent to the iPad desktop. */
@SuppressLint("ViewConstructor")
private class PadSurface(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private var gestureX = 0f
    private var gestureY = 0f
    private var touching = false
    private var fingerX = 0f
    private var fingerY = 0f
    private val surface = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(12, 14, 18) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(40, 46, 56) }
    private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val label = context.getString(R.string.ipad_pad)

    private val gestures = TouchpadGestures(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), object : PointerGestures.Listener {
        override fun onMove(x: Float, y: Float) {
            val w = width.coerceAtLeast(1).toFloat()
            IpadRelay.move((x - gestureX) / w, (y - gestureY) / w)
            gestureX = x; gestureY = y
        }
        override fun onButton(button: Int, pressed: Boolean, x: Float, y: Float) {
            when (button) {
                PointerGestures.BTN_LEFT -> IpadRelay.button(1, pressed)
                PointerGestures.BTN_MIDDLE -> IpadRelay.button(2, pressed)
                PointerGestures.BTN_RIGHT -> IpadRelay.button(3, pressed)
            }
        }
        override fun onWheel(steps: Int) {}
        override fun onScroll(dx: Float, dy: Float) = IpadRelay.scroll(dx, dy)
        override fun onScrollEnd() = IpadRelay.scrollEnd()
        override fun onLongPress() { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }).apply {
        bounds = RectF(-1e9f, -1e9f, 1e9f, 1e9f)
        desktop = true
    }

    override fun onDraw(canvas: Canvas) {
        val inset = 12 * density
        rect.set(inset, inset, width - inset, height - inset)
        val radius = 20 * density
        canvas.drawRoundRect(rect, radius, radius, surface)
        edge.strokeWidth = density
        canvas.drawRoundRect(rect, radius, radius, edge)
        caption.textSize = 12 * density
        caption.color = if (touching) Color.rgb(90, 160, 255) else Color.rgb(110, 118, 130)
        canvas.drawText(label, width / 2f, inset + 28 * density, caption)
        if (touching) {
            val r = min(56 * density, min(width, height) / 3f)
            glow.shader = RadialGradient(fingerX, fingerY, r, Color.argb(70, 90, 160, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawCircle(fingerX, fingerY, r, glow)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            gestureX = 0f; gestureY = 0f
            gestures.place(0f, 0f)
        }
        touching = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
        fingerX = event.x; fingerY = event.y
        gestures.onTouch(event)
        invalidate()
        return true
    }
}

/**
 * The soft keyboard for the iPad desktop: always a text field, so it composes in any language.
 * Composing and committed text go through the iPad desktop's own instance of DroidDeck's input
 * method ([IpadTextInput]: the field there shows the composition, and Anthy's mode does not matter,
 * since that engine stands in for it while the keyboard is open), or are typed through the relay
 * when that engine is not reachable. The composition also shows on this screen ([onComposing]).
 * Keys (Backspace, Enter, arrows) go as keys.
 */
@SuppressLint("ViewConstructor")
private class PadKeyboard(
    context: Context,
    private val onComposing: (String) -> Unit,
    private val onShown: (Boolean) -> Unit,
) : View(context) {
    private val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    var shown = false
        private set
    private var imeShowing = false

    init {
        isFocusable = false
        isFocusableInTouchMode = false
    }

    override fun onCheckIsTextEditor(): Boolean = shown

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        IpadTextInput.connect(context)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!shown) return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return Connection()
    }

    fun toggle() = if (shown) hide() else show()

    fun show() {
        shown = true
        IpadTextInput.connect(context)
        IpadTextInput.keyboardShown(true)
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        imm.restartInput(this)
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        onShown(true)
    }

    fun hide() {
        imm.hideSoftInputFromWindow(windowToken, 0)
        dismissed()
    }

    private fun dismissed() {
        shown = false
        IpadTextInput.keyboardShown(false)
        isFocusable = false
        isFocusableInTouchMode = false
        clearFocus()
        onComposing("")
        onShown(false)
    }

    /** The window's insets (the activity forwards them: a view inside Compose may not get them). */
    fun windowInsets(insets: WindowInsets) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val visible = insets.isVisible(WindowInsets.Type.ime())
        if (visible != imeShowing) {
            imeShowing = visible
            // The keyboard's own hide key, or back: the next press of the button shows it again.
            if (!visible && shown) dismissed()
        }
    }

    private inner class Connection : BaseInputConnection(this, false) {
        private var composing = ""

        private fun compose(text: String, cursor: Int = text.codePointCount(0, text.length)) {
            val had = composing.isNotEmpty()
            composing = text
            onComposing(text)
            if (text.isNotEmpty() || had) IpadTextInput.preedit(text, cursor)
        }

        private fun type(text: String) {
            if (text.isNotEmpty() && !IpadTextInput.commit(text)) IpadRelay.text(text)
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            composing = ""
            onComposing("")
            type(text?.toString().orEmpty())
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val t = text?.toString().orEmpty()
            compose(t, if (newCursorPosition > 0) t.codePointCount(0, t.length) else 0)
            return true
        }

        override fun finishComposingText(): Boolean {
            val text = composing
            composing = ""
            onComposing("")
            type(text)
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (composing.isNotEmpty()) compose("")
            repeat(beforeLength) { IpadRelay.tap("BackSpace") }
            repeat(afterLength) { IpadRelay.tap("Delete") }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            val down = event.action == KeyEvent.ACTION_DOWN
            val ch = event.unicodeChar
            // Characters as text (the keyboard's shift state is in them); Enter, Tab, Backspace,
            // arrows as keys.
            if (ch >= 0x20) {
                if (down) IpadRelay.text(String(Character.toChars(ch)))
            } else IpadKeys.sym(event.keyCode)?.let { IpadRelay.key(it, down) }
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            IpadRelay.tap("Return")
            return true
        }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
        override fun getSelectedText(flags: Int): CharSequence? = null
    }
}
