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

    /**
     * Dirección del panel web con la clave de administración en el fragmento (`#clave=…`): el navegador no manda
     * el fragmento al servidor ni lo guarda en el historial una vez que el panel lo lee y lo borra.
     */
    fun panel(host: String, puerto: Int, claveAdmin: String) =
        "http://$host:$puerto/#clave=${URLEncoder.encode(claveAdmin, "UTF-8")}"

    private fun bitmap(texto: String, lado: Int): Bitmap {
        val m = QRCodeWriter().encode(
            texto, BarcodeFormat.QR_CODE, lado, lado,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2),
        )
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    }

    fun qr(texto: String, lado: Int = 720): ImageBitmap = bitmap(texto, lado).asImageBitmap()

    /** El mismo QR como PNG, para el panel web. */
    fun qrPng(texto: String, lado: Int = 480): ByteArray =
        java.io.ByteArrayOutputStream().also { bitmap(texto, lado).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}
