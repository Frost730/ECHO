package com.echo.offlinecommunications.core.network

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter

object QrCodeGenerator {
    fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? {
        return runCatching {
            val hints = mapOf(EncodeHintType.MARGIN to 1)
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            for (x in 0 until sizePx) {
                for (y in 0 until sizePx) {
                    bmp.setPixel(
                        x,
                        y,
                        if (matrix[x, y]) Color.parseColor("#080E13") else Color.parseColor("#E2F5ED")
                    )
                }
            }
            bmp
        }.getOrNull()
    }

    fun buildHotspotWifiQrPayload(ssid: String, passphrase: String): String {
        val escapedSsid = escapeWifiField(ssid)
        val escapedPass = escapeWifiField(passphrase)
        return "WIFI:T:WPA;S:$escapedSsid;P:$escapedPass;;"
    }

    /**
     * Parses a standard ZXing Wi-Fi QR string (`WIFI:T:WPA;S:<ssid>;P:<pass>;;`) into `(ssid, passphrase)`.
     */
    fun parseHotspotWifiQrPayload(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("WIFI:", ignoreCase = true)) return null
        val body = trimmed.substring(5)
        val fields = mutableMapOf<String, String>()
        val token = StringBuilder()
        var escaped = false
        for (ch in body) {
            if (escaped) {
                token.append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == ';') {
                val part = token.toString()
                token.clear()
                val idx = part.indexOf(':')
                if (idx > 0) {
                    fields[part.substring(0, idx).uppercase()] = part.substring(idx + 1)
                }
            } else {
                token.append(ch)
            }
        }
        if (token.isNotEmpty()) {
            val part = token.toString()
            val idx = part.indexOf(':')
            if (idx > 0) {
                fields[part.substring(0, idx).uppercase()] = part.substring(idx + 1)
            }
        }
        val ssid = fields["S"]?.takeIf { it.isNotBlank() } ?: return null
        val pass = fields["P"].orEmpty()
        return ssid to pass
    }

    /**
     * Decodes a QR code string from an in-memory Android Bitmap using ZXing.
     */
    fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return decodeLuminanceSource(RGBLuminanceSource(width, height, pixels))
    }

    /**
     * Decodes a QR code directly from a Camera2 Y-plane buffer (YUV_420_888).
     */
    fun decodeQrFromYuv(
        yData: ByteArray,
        width: Int,
        height: Int
    ): String? {
        if (width <= 0 || height <= 0 || yData.size < width * height) return null
        val source = PlanarYUVLuminanceSource(yData, width, height, 0, 0, width, height, false)
        return decodeLuminanceSource(source)
    }

    private fun decodeLuminanceSource(source: LuminanceSource): String? {
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
        )
        val reader = MultiFormatReader()
        return runCatching {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        }.recoverCatching {
            reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), hints).text
        }.getOrNull()
    }

    private fun escapeWifiField(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(":", "\\:")
            .replace(",", "\\,")
    }

    fun buildChannelInviteUri(
        channelId: String,
        channelNumber: Int,
        channelName: String,
        ownerDeviceId: String,
        isPrivateProtected: Boolean,
        inviteSecretBase64: String?
    ): String {
        val encodedName = android.net.Uri.encode(channelName)
        val secretPart = inviteSecretBase64?.let { "&k=$it" } ?: ""
        return "echo://join?id=$channelId&num=$channelNumber&name=$encodedName&owner=$ownerDeviceId&priv=$isPrivateProtected$secretPart"
    }

    data class ParsedChannelInvite(
        val channelId: String,
        val channelNumber: Int,
        val channelName: String,
        val ownerDeviceId: String,
        val isPrivateProtected: Boolean,
        val inviteSecretBase64: String?
    )

    fun parseChannelInviteUri(raw: String): ParsedChannelInvite? {
        return runCatching {
            val uri = android.net.Uri.parse(raw.trim())
            if (uri.scheme != "echo" || uri.host != "join") return null
            val id = uri.getQueryParameter("id")?.takeIf { it.isNotBlank() } ?: return null
            val num = uri.getQueryParameter("num")?.toIntOrNull() ?: 1
            val name = uri.getQueryParameter("name")?.takeIf { it.isNotBlank() } ?: "Channel $num"
            val owner = uri.getQueryParameter("owner") ?: ""
            val priv = uri.getQueryParameter("priv")?.toBooleanStrictOrNull() ?: false
            val key = uri.getQueryParameter("k")
            ParsedChannelInvite(id, num, name, owner, priv, key)
        }.getOrNull()
    }
}
