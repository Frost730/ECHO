package com.echo.offlinecommunications.core.network

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrCodeGeneratorTest {

    @Test
    fun `hotspot Wi-Fi QR payload round-trips with escaped delimiters`() {
        val ssid = "ECHO:Unit;Alpha\\1"
        val pass = "p@ss;word:123\\!"
        val qr = QrCodeGenerator.buildHotspotWifiQrPayload(ssid, pass)

        val parsed = QrCodeGenerator.parseHotspotWifiQrPayload(qr)
        assertEquals(ssid to pass, parsed)
    }

    @Test
    fun `parseHotspotWifiQrPayload handles unordered fields and rejects non-wifi codes`() {
        val parsed = QrCodeGenerator.parseHotspotWifiQrPayload("WIFI:P:secret12;S:AndroidShare_1234;T:WPA;;")
        assertEquals("AndroidShare_1234" to "secret12", parsed)

        val openNet = QrCodeGenerator.parseHotspotWifiQrPayload("WIFI:T:nopass;S:OpenSquad;;")
        assertEquals("OpenSquad" to "", openNet)

        assertNull(QrCodeGenerator.parseHotspotWifiQrPayload("echo://join?id=ch-1"))
        assertNull(QrCodeGenerator.parseHotspotWifiQrPayload("WIFI:T:WPA;P:missingSsid;;"))
    }

    @Test
    fun `decodeQrFromYuv decodes rendered hotspot QR matrix`() {
        val payload = QrCodeGenerator.buildHotspotWifiQrPayload("AndroidShare_9012", "abcd1234ef")
        val size = 240
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
        val yPlane = ByteArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                yPlane[y * size + x] = if (matrix[x, y]) 16.toByte() else 235.toByte()
            }
        }
        val decoded = QrCodeGenerator.decodeQrFromYuv(yPlane, size, size)
        assertEquals(payload, decoded)
    }
}
