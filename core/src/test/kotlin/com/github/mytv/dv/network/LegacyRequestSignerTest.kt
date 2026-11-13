package com.github.mytv.dv.network

import kotlin.test.Test
import kotlin.test.assertEquals

class LegacyRequestSignerTest {
    private val signer = LegacyRequestSigner({ 1700000000000L }, { 1234 }, { 5 })

    // Independent Python ABogus fixture with the current smali's fingerprint and UA digest.
    @Test fun `get signature matches reference including unicode and reserved characters`() {
        assertEquals(
            "E7mhBm0fDDVp6D6g56KLfY3q6XmVYmQI0SVkMD2fMaDOqL39HMYh9exoIBGvXY8jwG/-IeEjy4hbT3ohrQ2y0Hwf9W0L/25ksDSkKl5Q5xSSs1X9eghgJ04qmkt5SMx2RvB-rOXmqhZHKRbp09oHmhK4b1dzFgf3qJLzRD==",
            signer.sign("GET", linkedMapOf("keyword" to "中文 A+B", "msToken" to "")),
        )
    }

    @Test fun `post signature matches reference`() {
        assertEquals(
            "E7mhBm0fDDVp6D6g56KLfY3q6XBHYmQI0SVkMD2fMSfOqL39HMYh9exoIBGvXY8jwG/-IeEjy4hbT3ohrQ2y0Hwf9W0L/25ksDSkKl5Q5xSSs1X9eghgJ04qmkt5SMx2RvB-rOXmqhZHKRbp09oHmhK4b1dzFgf3qJLzSf==",
            signer.sign("POST", linkedMapOf("keyword" to "中文 A+B", "msToken" to "")),
        )
    }

    @Test fun `signing normalizes credentials without mutating input`() {
        val input = linkedMapOf("keyword" to "中文 A+B", "msToken" to "synthetic-token", "a_bogus" to "previous")
        val snapshot = input.toMap()
        assertEquals(signer.sign("GET", linkedMapOf("keyword" to "中文 A+B")), signer.sign("GET", input))
        assertEquals(snapshot, input)
    }
}
