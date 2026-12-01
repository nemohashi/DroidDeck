package com.droiddeck.launcher.input

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IpadKeysTest {
    @Test fun keysGoByTheirXKeysymNames() {
        assertEquals("Return", IpadKeys.sym(KeyEvent.KEYCODE_ENTER))
        assertEquals("BackSpace", IpadKeys.sym(KeyEvent.KEYCODE_DEL))
        assertEquals("Delete", IpadKeys.sym(KeyEvent.KEYCODE_FORWARD_DEL))
        assertEquals("Control_L", IpadKeys.sym(KeyEvent.KEYCODE_CTRL_LEFT))
        assertEquals("Left", IpadKeys.sym(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("a", IpadKeys.sym(KeyEvent.KEYCODE_A))
        assertEquals("z", IpadKeys.sym(KeyEvent.KEYCODE_Z))
        assertEquals("0", IpadKeys.sym(KeyEvent.KEYCODE_0))
        assertEquals("9", IpadKeys.sym(KeyEvent.KEYCODE_9))
        assertEquals("F1", IpadKeys.sym(KeyEvent.KEYCODE_F1))
        assertEquals("F12", IpadKeys.sym(KeyEvent.KEYCODE_F12))
        assertEquals("Zenkaku_Hankaku", IpadKeys.sym(KeyEvent.KEYCODE_ZENKAKU_HANKAKU))
        assertEquals("Hangul", IpadKeys.sym(KeyEvent.KEYCODE_KANA))
        assertEquals("Hangul_Hanja", IpadKeys.sym(KeyEvent.KEYCODE_EISU))
    }

    @Test fun controllerAndSystemKeysAreLeftAlone() {
        assertNull(IpadKeys.sym(KeyEvent.KEYCODE_BUTTON_A))
        assertNull(IpadKeys.sym(KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(IpadKeys.sym(KeyEvent.KEYCODE_BACK))
    }
}
