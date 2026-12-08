package com.jeiel85.badasugi

import com.jeiel85.badasugi.data.Settings
import com.jeiel85.badasugi.data.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 화면 밝기: 기본은 휴대폰 설정을 따르고, 밝게 · 어둡게는 휴대폰 설정과 상관없이 */
class ThemeModeTest {
    @Test
    fun followsThePhoneByDefault() {
        assertEquals(ThemeMode.SYSTEM, Settings().theme)
        assertTrue(ThemeMode.SYSTEM.dark(systemDark = true))
        assertFalse(ThemeMode.SYSTEM.dark(systemDark = false))
    }

    @Test
    fun lightAndDarkIgnoreThePhone() {
        for (system in listOf(true, false)) {
            assertFalse(ThemeMode.LIGHT.dark(system))
            assertTrue(ThemeMode.DARK.dark(system))
        }
    }
}
