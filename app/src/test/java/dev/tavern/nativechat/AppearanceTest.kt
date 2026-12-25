package dev.tavern.nativechat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun modesFollowOnlyWhenRequested() {
        for (night in listOf(false, true)) {
            assertEquals(night, NightMode.SYSTEM.isDark(night))
            assertTrue(NightMode.DARK.isDark(night))
            assertFalse(NightMode.LIGHT.isDark(night))
        }
    }

    @Test fun allPalettePairsKeepChatAndControlsLegible() {
        assertEquals(12, Palette.entries.size)
        for (dark in listOf(false,true)) {
            assertEquals(Palette.entries.size, Palette.entries.map { it.accent(dark) }.distinct().size)
            for (palette in Palette.entries) {
                val colors = palette.scheme(dark)
                fun checkPair(foreground: Color, background: Color) {
                    val a = foreground.luminance()
                    val b = background.luminance()
                    val ratio = (maxOf(a,b)+.05f)/(minOf(a,b)+.05f)
                    assertTrue("$palette night=$dark contrast=$ratio foreground=$foreground background=$background",ratio >= 4.5f)
                }
                assertEquals(dark,colors.background.luminance()<.3f)
                for (surface in listOf(colors.background,colors.surface,colors.primaryContainer)) {
                    checkPair(colors.primary,surface)
                    checkPair(colors.onSurface,surface)
                    checkPair(colors.onSurfaceVariant,surface)
                }
                checkPair(colors.onPrimary,colors.primary)
                val doc = panelDocument("<head></head><body>example</body>", colors, dark)
                assertTrue(doc.contains("color-scheme:" + if (dark) "dark" else "light"))
                assertTrue(doc.endsWith("</head><body>example</body>"))
            }
        }
    }
}
