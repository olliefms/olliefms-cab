package org.olliefms.cab

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.olliefms.cab.core.PairingLink
import org.olliefms.cab.ui.readCode

class ReadCodeTest {
    @Test
    fun `reads the office's code from a camera image`() {
        val text = "olliefms-cab://pair?server=https%3A%2F%2Ffleet.example.com&code=7KQ4MX2B9T"
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 320, 320)
        // Rows padded to a stride, the last one cut short, as cameras give them.
        val stride = 384
        val image = ByteArray(stride * 319 + 320) { i -> if (i % stride < 320 && code.get(i % stride, i / stride)) 20 else -56 }
        assertEquals(PairingLink("https://fleet.example.com", "7KQ4MX2B9T"), readCode(image, stride, 320, 320)?.let(PairingLink::parse))
        assertNull(readCode(ByteArray(stride * 320), stride, 320, 320))
    }
}
