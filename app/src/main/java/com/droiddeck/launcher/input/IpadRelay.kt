package com.droiddeck.launcher.input

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * The iPad desktop's input, for the iPad pad screen ([com.droiddeck.launcher.ui.IpadPadActivity]).
 * The iPad desktop is a second X display in the session (Xvnc :1, the fork's local/linux/vnc), and
 * its ipad-relay listens on a socket in the Wayland runtime dir, shared with the guest the way the
 * guest input method's is ([GuestTextInput]); what is sent there is replayed on that display.
 * One JSON object per line; messages go out in order on one thread, and a failed write drops the
 * connection, which the next message tries again.
 */
object IpadRelay {
    private const val TAG = "IpadRelay"
    internal const val SOCKET = ".wayland-rt/droiddeck-ipad.sock"

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "ipad-relay").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    @Volatile private var context: Context? = null
    private var socket: LocalSocket? = null
    private var out: OutputStream? = null

    /** The last attempt reached the relay. */
    @Volatile var connected = false
        private set

    fun socketFile(context: Context) = File(context.filesDir, SOCKET)

    /** Whether the iPad desktop's relay is up: its socket is there. */
    fun available(context: Context) = socketFile(context).exists()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun connect(context: Context) {
        this.context = context.applicationContext
        writer.execute { ensure() }
    }

    fun move(fx: Float, fy: Float) = send(JSONObject().put("t", "move").put("x", fx.toDouble()).put("y", fy.toDouble()))

    /** [button]: 1 left, 2 middle, 3 right. */
    fun button(button: Int, down: Boolean) = send(JSONObject().put("t", "button").put("b", button).put("down", down))

    /** Pad pixels the fingers moved, anchor minus now: positive is up (and left). */
    fun scroll(dx: Float, dy: Float) = send(JSONObject().put("t", "scroll").put("x", dx.toDouble()).put("y", dy.toDouble()))

    fun scrollEnd() = send(JSONObject().put("t", "scroll_end"))

    /** A key by its X keysym name ([IpadKeys]). */
    fun key(sym: String, down: Boolean) = send(JSONObject().put("t", "key").put("sym", sym).put("down", down))

    fun tap(sym: String) { key(sym, true); key(sym, false) }

    fun text(text: String) { if (text.isNotEmpty()) send(JSONObject().put("t", "text").put("s", text)) }

    fun releaseAll() = send(JSONObject().put("t", "release"))

    fun close() = writer.execute { drop() }

    private fun send(message: JSONObject) {
        val line = (message.toString() + "\n").toByteArray(Charsets.UTF_8)
        writer.execute {
            // Twice: a relay restarted since the last message leaves a dead connection, found by
            // writing to it; the message goes again on a new one.
            repeat(2) {
                if (!ensure()) return@execute
                try {
                    out?.write(line)
                    out?.flush()
                    return@execute
                } catch (e: IOException) {
                    Log.i(TAG, "relay write: $e")
                    drop()
                }
            }
        }
    }

    private fun ensure(): Boolean {
        if (out != null) return true
        val ctx = context ?: return false
        val path = socketFile(ctx)
        val s = LocalSocket()
        val ok = try {
            if (!path.exists()) throw IOException("no socket")
            s.connect(LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM))
            socket = s
            out = s.outputStream
            true
        } catch (e: IOException) {
            runCatching { s.close() }
            false
        }
        setConnected(ok)
        if (ok) Log.i(TAG, "connected to the iPad desktop")
        return ok
    }

    private fun drop() {
        runCatching { socket?.close() }
        socket = null
        out = null
        setConnected(false)
    }

    private fun setConnected(on: Boolean) {
        if (connected == on) return
        connected = on
        listeners.forEach { it() }
    }
}

/** Android key codes as the X keysym names the iPad desktop's relay types. */
object IpadKeys {
    private val named = mapOf(
        android.view.KeyEvent.KEYCODE_ENTER to "Return",
        android.view.KeyEvent.KEYCODE_NUMPAD_ENTER to "KP_Enter",
        android.view.KeyEvent.KEYCODE_DEL to "BackSpace",
        android.view.KeyEvent.KEYCODE_FORWARD_DEL to "Delete",
        android.view.KeyEvent.KEYCODE_TAB to "Tab",
        android.view.KeyEvent.KEYCODE_ESCAPE to "Escape",
        android.view.KeyEvent.KEYCODE_SPACE to "space",
        android.view.KeyEvent.KEYCODE_DPAD_LEFT to "Left",
        android.view.KeyEvent.KEYCODE_DPAD_RIGHT to "Right",
        android.view.KeyEvent.KEYCODE_DPAD_UP to "Up",
        android.view.KeyEvent.KEYCODE_DPAD_DOWN to "Down",
        android.view.KeyEvent.KEYCODE_MOVE_HOME to "Home",
        android.view.KeyEvent.KEYCODE_MOVE_END to "End",
        android.view.KeyEvent.KEYCODE_PAGE_UP to "Prior",
        android.view.KeyEvent.KEYCODE_PAGE_DOWN to "Next",
        android.view.KeyEvent.KEYCODE_INSERT to "Insert",
        android.view.KeyEvent.KEYCODE_CTRL_LEFT to "Control_L",
        android.view.KeyEvent.KEYCODE_CTRL_RIGHT to "Control_R",
        android.view.KeyEvent.KEYCODE_SHIFT_LEFT to "Shift_L",
        android.view.KeyEvent.KEYCODE_SHIFT_RIGHT to "Shift_R",
        android.view.KeyEvent.KEYCODE_ALT_LEFT to "Alt_L",
        android.view.KeyEvent.KEYCODE_ALT_RIGHT to "Alt_R",
        android.view.KeyEvent.KEYCODE_META_LEFT to "Super_L",
        android.view.KeyEvent.KEYCODE_META_RIGHT to "Super_R",
        android.view.KeyEvent.KEYCODE_CAPS_LOCK to "Caps_Lock",
        android.view.KeyEvent.KEYCODE_MINUS to "minus",
        android.view.KeyEvent.KEYCODE_EQUALS to "equal",
        android.view.KeyEvent.KEYCODE_LEFT_BRACKET to "bracketleft",
        android.view.KeyEvent.KEYCODE_RIGHT_BRACKET to "bracketright",
        android.view.KeyEvent.KEYCODE_BACKSLASH to "backslash",
        android.view.KeyEvent.KEYCODE_SEMICOLON to "semicolon",
        android.view.KeyEvent.KEYCODE_APOSTROPHE to "apostrophe",
        android.view.KeyEvent.KEYCODE_GRAVE to "grave",
        android.view.KeyEvent.KEYCODE_COMMA to "comma",
        android.view.KeyEvent.KEYCODE_PERIOD to "period",
        android.view.KeyEvent.KEYCODE_SLASH to "slash",
        // A Mac keyboard's かな and 英数 (HID Lang1 / Lang2): as the session's desktop gets them (their
        // scan codes, KEY_HANGEUL / KEY_HANJA), the keysyms Anthy's mode shortcuts are bound to.
        android.view.KeyEvent.KEYCODE_KANA to "Hangul",
        android.view.KeyEvent.KEYCODE_EISU to "Hangul_Hanja",
        android.view.KeyEvent.KEYCODE_HENKAN to "Henkan_Mode",
        android.view.KeyEvent.KEYCODE_MUHENKAN to "Muhenkan",
        android.view.KeyEvent.KEYCODE_ZENKAKU_HANKAKU to "Zenkaku_Hankaku",
    )

    /** The keysym name for [keyCode], or null for keys the desktop has no use for. */
    fun sym(keyCode: Int): String? = named[keyCode] ?: when (keyCode) {
        in android.view.KeyEvent.KEYCODE_A..android.view.KeyEvent.KEYCODE_Z ->
            ('a' + (keyCode - android.view.KeyEvent.KEYCODE_A)).toString()
        in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 ->
            ('0' + (keyCode - android.view.KeyEvent.KEYCODE_0)).toString()
        in android.view.KeyEvent.KEYCODE_F1..android.view.KeyEvent.KEYCODE_F12 ->
            "F" + (keyCode - android.view.KeyEvent.KEYCODE_F1 + 1)
        else -> null
    }
}
