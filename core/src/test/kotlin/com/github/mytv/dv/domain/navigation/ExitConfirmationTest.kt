package com.github.mytv.dv.domain.navigation

import kotlin.test.*

class ExitConfirmationTest {
    @Test fun `first press prompts even near boot then second press exits`() {
        val confirmation = ExitConfirmation()
        assertFalse(confirmation.shouldExit(10))
        assertTrue(confirmation.shouldExit(1000))
        assertFalse(confirmation.shouldExit(1001))
    }
    @Test fun `timeout reset and clock reversal require a new confirmation`() {
        val confirmation = ExitConfirmation()
        assertFalse(confirmation.shouldExit(3000))
        assertFalse(confirmation.shouldExit(5000))
        assertFalse(confirmation.shouldExit(4000))
        confirmation.reset()
        assertFalse(confirmation.shouldExit(4500))
        assertTrue(confirmation.shouldExit(6499))
    }
}
