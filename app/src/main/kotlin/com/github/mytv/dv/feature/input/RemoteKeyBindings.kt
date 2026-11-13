package com.github.mytv.dv.feature.input

import android.view.KeyEvent

/** Hardware aliases confirmed in the legacy application's key callback table. */
internal object RemoteKeyBindings {
    fun isConfirm(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    fun isMenu(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_MENU ||
        keyCode == KeyEvent.KEYCODE_SETTINGS || keyCode == KeyEvent.KEYCODE_HELP || keyCode == KeyEvent.KEYCODE_H

    fun adjacentOffset(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> -1
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> 1
        else -> null
    }
}
