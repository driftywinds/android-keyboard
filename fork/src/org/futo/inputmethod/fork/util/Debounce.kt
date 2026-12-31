package org.futo.inputmethod.fork.util

import android.os.Handler
import android.os.SystemClock

object Debounce {
    /** Runs [action] on [handler] once [delayMs] have passed without another call for [token]. */
    fun run(handler: Handler, token: Any, delayMs: Long, action: () -> Unit) {
        handler.removeCallbacksAndMessages(token)
        handler.postAtTime({ action() }, token, SystemClock.uptimeMillis() + delayMs)
    }
}
