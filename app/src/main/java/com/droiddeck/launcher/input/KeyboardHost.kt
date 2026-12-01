package com.droiddeck.launcher.input

import android.app.Activity
import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

class KeyboardHost(
    context: Context,
    private val sendKeyEvent: (KeyEvent) -> Boolean,
) : View(context) {
    constructor(activity: Activity) : this(activity, { activity.dispatchKeyEvent(it) })

    private val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private val map: KeyCharacterMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
    var shown = false
        private set
    var imeShowing = false
        private set
    var onImeChanged: ((Boolean) -> Unit)? = null
    val hideMeansDismissal: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || (shown && imeShowing)

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        visibility = VISIBLE
        layoutParams = android.widget.FrameLayout.LayoutParams(1, 1)
    }

    override fun onCheckIsTextEditor(): Boolean = shown

    private val guestFocusChanged = { if (shown) imm.restartInput(this) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        GuestTextInput.addListener(guestFocusChanged)
        GuestTextInput.connect(context)
    }

    override fun onDetachedFromWindow() {
        GuestTextInput.removeListener(guestFocusChanged)
        super.onDetachedFromWindow()
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!shown) return null
        // A text field under the guest's input method takes text as it is, so the keyboard may
        // compose, in any of its languages; elsewhere it sends what was pressed, key by key.
        outAttrs.inputType = if (GuestTextInput.focused) InputType.TYPE_CLASS_TEXT
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return KeyConnection()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val visible = insets.isVisible(WindowInsets.Type.ime())
            if (visible != imeShowing) {
                imeShowing = visible
                // The system hides the keyboard too (back, its own hide key): the guest's input
                // method gets its engine back, and the next toggle shows rather than hides nothing.
                if (!visible && shown) dismissed()
                onImeChanged?.invoke(visible)
            }
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || keyCode != KeyEvent.KEYCODE_BACK || !shown) {
            return super.onKeyPreIme(keyCode, event)
        }
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            hide()
            onImeChanged?.invoke(false)
        }
        return true
    }

    fun toggle() = if (shown && (imeVisible() || imeOnAnotherScreen)) hide() else show()

    private fun imeVisible() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
        rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != false

    /**
     * The AYN Thor (Settings.System ime_show_on_second=1) shows the keyboard on its second screen whichever
     * window asks, so this window's insets never see it: whether it is up is [shown], and
     * [imeClosedElsewhere] reports it closing.
     */
    val imeOnAnotherScreen: Boolean
        get() = display?.displayId == android.view.Display.DEFAULT_DISPLAY && runCatching {
            android.provider.Settings.System.getInt(context.contentResolver, "ime_show_on_second", 0) == 1
        }.getOrDefault(false)

    fun imeClosedElsewhere() {
        if (!shown || imeShowing || !imeOnAnotherScreen) return
        dismissed()
        onImeChanged?.invoke(false)
    }

    fun show() {
        shown = true
        GuestTextInput.connect(context)
        GuestTextInput.keyboardShown(true)
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        imm.restartInput(this)
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun hide() {
        imm.hideSoftInputFromWindow(windowToken, 0)
        dismissed()
    }

    private fun dismissed() {
        shown = false
        GuestTextInput.keyboardShown(false)
        isFocusable = false
        isFocusableInTouchMode = false
        clearFocus()
    }

    fun type(text: CharSequence?) {
        if (text.isNullOrEmpty()) return
        val events = map.getEvents(text.toString().toCharArray())
        if (events != null) {
            for (event in events) sendKeyEvent(event)
        } else {
            for (ch in text) {
                val t = System.currentTimeMillis()
                val down = KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, 0)
                sendKeyEvent(CharKeyEvent(down, ch))
                sendKeyEvent(CharKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP), ch))
            }
        }
    }

    fun tap(keyCode: Int) {
        val t = System.currentTimeMillis()
        sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0))
        sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private inner class KeyConnection : BaseInputConnection(this, false) {
        private var composing = ""

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val guest = GuestTextInput.focused
            if (guest && composing.isNotEmpty() && text.isNullOrEmpty()) GuestTextInput.preedit("", 0)
            composing = ""
            if (text.isNullOrEmpty()) return true
            if (guest && GuestTextInput.commit(text)) return true
            type(text)
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!GuestTextInput.focused) return true
            composing = text?.toString().orEmpty()
            val cursor = if (newCursorPosition > 0) composing.codePointCount(0, composing.length) else 0
            GuestTextInput.preedit(composing, cursor)
            return true
        }

        override fun finishComposingText(): Boolean {
            val text = composing
            composing = ""
            if (text.isNotEmpty() && GuestTextInput.focused) GuestTextInput.commit(text)
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (composing.isNotEmpty()) {
                composing = ""
                if (GuestTextInput.focused) GuestTextInput.preedit("", 0)
            }
            repeat(beforeLength) { tap(KeyEvent.KEYCODE_DEL) }
            repeat(afterLength) { tap(KeyEvent.KEYCODE_FORWARD_DEL) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean = this@KeyboardHost.sendKeyEvent(event)

        override fun performEditorAction(actionCode: Int): Boolean {
            tap(KeyEvent.KEYCODE_ENTER)
            return true
        }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
        override fun getSelectedText(flags: Int): CharSequence? = null
    }

    private class CharKeyEvent(origin: KeyEvent, private val ch: Char) : KeyEvent(origin) {
        override fun getUnicodeChar(): Int = ch.code
        override fun getUnicodeChar(metaState: Int): Int = ch.code
    }
}
