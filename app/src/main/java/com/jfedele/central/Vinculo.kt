package com.jfedele.central

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URLEncoder

/** QR que escanea WOL-Android: `wolcentral://vincular?v=1&n=<nombre>&h=<ip,ip>&p=<puerto>&k=<clave>`. */
object Vinculo {
    fun enlace(nombre: String, hosts: List<String>, puerto: Int, clave: String): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        return "wolcentral://vincular?v=1&n=${e(nombre)}&h=${e(hosts.joinToString(","))}&p=$puerto&k=${e(clave)}"
    }

    fun qr(texto: String, lado: Int = 720): ImageBitmap {
        val m = QRCodeWriter().encode(
            texto, BarcodeFormat.QR_CODE, lado, lado,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2),
        )
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}
