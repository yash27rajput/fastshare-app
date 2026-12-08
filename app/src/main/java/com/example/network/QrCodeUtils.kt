package com.example.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import com.example.model.NearbyDevice
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

sealed interface ParsedQrResult {
    data class FastSharePeer(val device: NearbyDevice, val pin: String?) : ParsedQrResult
    data object Invalid : ParsedQrResult
}

object QrCodeUtils {

    fun buildAppQrPayload(
        ip: String,
        tcpPort: Int,
        httpPort: Int,
        pin: String,
        deviceName: String
    ): String {
        val encodedName = URLEncoder.encode(deviceName.take(32), StandardCharsets.UTF_8.name())
        return "fastshare://$ip:$tcpPort?pin=$pin&http=$httpPort&name=$encodedName"
    }

    fun buildWebQrPayload(ip: String, httpPort: Int, @Suppress("UNUSED_PARAMETER") pin: String? = null): String {
        // Security: never expose authentication PINs in HTTP URL query parameters.
        return "http://$ip:$httpPort"
    }

    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap? {
        if (content.isBlank() || sizePx <= 0) return null
        return try {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1,
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun decodeFromYuvPlane(
        yBytes: ByteArray,
        width: Int,
        height: Int
    ): String? {
        return try {
            val source = PlanarYUVLuminanceSource(
                yBytes,
                width,
                height,
                0,
                0,
                width,
                height,
                false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val reader = MultiFormatReader().apply {
                setHints(
                    mapOf(
                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        DecodeHintType.TRY_HARDER to true,
                        DecodeHintType.ALSO_INVERTED to true
                    )
                )
            }
            reader.decodeWithState(bitmap).text
        } catch (_: Exception) {
            null
        }
    }

    fun decodeFromImageUri(context: Context, uri: Uri): String? {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            val maxDim = maxOf(options.outWidth, options.outHeight)
            var sampleSize = 1
            while (maxDim / (sampleSize * 2) >= 1080) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            try {
                val width = bitmap.width
                val height = bitmap.height
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                val source = RGBLuminanceSource(width, height, pixels)
                val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
                val reader = MultiFormatReader().apply {
                    setHints(
                        mapOf(
                            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                            DecodeHintType.TRY_HARDER to true,
                            DecodeHintType.ALSO_INVERTED to true
                        )
                    )
                }
                reader.decode(binaryBitmap).text
            } finally {
                bitmap.recycle()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun parseQrPayload(raw: String): ParsedQrResult {
        val text = raw.trim()
        if (text.isEmpty()) return ParsedQrResult.Invalid

        return try {
            val uri = Uri.parse(text)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.trim().orEmpty()
            if (!NetworkUtils.isValidIpv4(host)) return ParsedQrResult.Invalid

            when (scheme) {
                "fastshare" -> {
                    val tcpPort = uri.port.takeIf { it in 1..65535 }
                        ?: LocalShareServer.PREFERRED_TCP_PORT
                    val httpPort = uri.getQueryParameter("http")?.toIntOrNull()
                        ?.takeIf { it in 1..65535 } ?: LocalShareServer.PREFERRED_HTTP_PORT
                    val pin = uri.getQueryParameter("pin")?.filter(Char::isDigit)?.take(4)
                        ?.takeIf { it.length == 4 }
                    val nameParam = uri.getQueryParameter("name")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Device ($host)"

                    ParsedQrResult.FastSharePeer(
                        device = NearbyDevice(
                            id = "qr-$host:$tcpPort",
                            name = nameParam,
                            ipAddress = host,
                            tcpPort = tcpPort,
                            httpPort = httpPort,
                            protocolLabel = "QR TCP",
                            turboSupported = true,
                            prefilledPin = pin
                        ),
                        pin = pin
                    )
                }

                "http", "https" -> {
                    val httpPort = uri.port.takeIf { it in 1..65535 }
                        ?: LocalShareServer.PREFERRED_HTTP_PORT
                    // Never trust or propagate PINs from HTTP URL query parameters
                    ParsedQrResult.FastSharePeer(
                        device = NearbyDevice(
                            id = "qr-http-$host",
                            name = "Device ($host)",
                            ipAddress = host,
                            tcpPort = LocalShareServer.PREFERRED_TCP_PORT,
                            httpPort = httpPort,
                            protocolLabel = "QR Wi-Fi",
                            turboSupported = true,
                            prefilledPin = null
                        ),
                        pin = null
                    )
                }

                else -> ParsedQrResult.Invalid
            }
        } catch (_: Exception) {
            ParsedQrResult.Invalid
        }
    }
}
