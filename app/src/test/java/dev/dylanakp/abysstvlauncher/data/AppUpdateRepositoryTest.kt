package dev.dylanakp.abysstvlauncher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateRepositoryTest {

    @Test
    fun parseVersionCode_parsesStandardSemverAndPrefixes() {
        assertEquals(20301, AppUpdateRepository.parseVersionCode("2.3.1"))
        assertEquals(20301, AppUpdateRepository.parseVersionCode("v2.3.1"))
        assertEquals(261100, AppUpdateRepository.parseVersionCode("v26.11.0-beta.1+42"))
        assertEquals(10400, AppUpdateRepository.parseVersionCode("V1.4"))
        assertEquals(10, AppUpdateRepository.parseVersionCode("10"))
    }

    @Test
    fun parseVersionCode_returnsZeroForInvalidInputs() {
        assertEquals(0, AppUpdateRepository.parseVersionCode(""))
        assertEquals(0, AppUpdateRepository.parseVersionCode("abc"))
        assertEquals(0, AppUpdateRepository.parseVersionCode("1.2.3.4"))
    }

    @Test
    fun parseVersionCode_ordersMinorVersionsNumerically() {
        assertTrue(
            AppUpdateRepository.parseVersionCode("v2.10.0") >
                AppUpdateRepository.parseVersionCode("v2.9.9")
        )
    }

    @Test
    fun isValidDownloadUrl_requiresHttps() {
        assertTrue(AppUpdateRepository.isValidDownloadUrl("https://github.com/DylanAkp/Abyss-Launcher/releases/download/26.12.0/Abyss-Launcher-26.12.0.apk"))
        assertFalse(AppUpdateRepository.isValidDownloadUrl("http://github.com/Abyss-Launcher.apk"))
        assertFalse(AppUpdateRepository.isValidDownloadUrl("file:///sdcard/app.apk"))
        assertFalse(AppUpdateRepository.isValidDownloadUrl(""))
    }
}
