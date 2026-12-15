package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActualizadorTest {
    private fun release(tag: String, assets: String, extra: String = "") =
        """{"tag_name":"$tag","draft":false,"prerelease":false,$extra "assets":[$assets]}"""

    private val apk = """{"name":"Central-1.1.apk","size":1900000,"browser_download_url":"https://github.com/K0W415KI/Central-Android/releases/download/v1.1/Central-1.1.apk"}"""

    @Test fun leeElUltimoRelease() {
        val p = Actualizador.parsear(release("v1.1", apk))!!
        assertEquals("1.1", p.version)
        assertEquals(1_900_000L, p.tamano)
        assertTrue(p.apk.endsWith("Central-1.1.apk"))
    }

    @Test fun ignoraLoQueNoSirve() {
        assertNull(Actualizador.parsear(release("v1.1", "")))
        assertNull(Actualizador.parsear(release("v1.1", apk).replace("\"prerelease\":false", "\"prerelease\":true")))
        assertNull(Actualizador.parsear(release("v1.1", apk.replace("https://", "http://"))))
        assertNull(Actualizador.parsear(release("", apk)))
    }

    @Test fun comparaVersiones() {
        assertTrue(Actualizador.esMasNueva("1.1", "1.0.9"))
        assertTrue(Actualizador.esMasNueva("1.10", "1.9"))
        assertFalse(Actualizador.esMasNueva("1.1", "1.1"))
        assertFalse(Actualizador.esMasNueva("1.0", "1.1"))
    }
}
