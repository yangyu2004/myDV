package com.github.mytv.dv.domain.navigation

/** Uses elapsed time supplied by the host, never wall-clock time. */
class ExitConfirmation {
    private var previousPressMillis: Long? = null

    fun shouldExit(elapsedMillis: Long): Boolean {
        val previous = previousPressMillis
        if (previous != null && elapsedMillis >= previous && elapsedMillis - previous < CONFIRMATION_WINDOW_MILLIS) {
            reset()
            return true
        }
        previousPressMillis = elapsedMillis
        return false
    }

    fun reset() { previousPressMillis = null }
    private companion object { const val CONFIRMATION_WINDOW_MILLIS = 2000L }
}
