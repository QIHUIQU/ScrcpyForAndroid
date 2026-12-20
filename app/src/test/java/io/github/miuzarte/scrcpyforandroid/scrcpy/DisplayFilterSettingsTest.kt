package io.github.miuzarte.scrcpyforandroid.scrcpy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayFilterSettingsTest {
    private val eps = 1e-4f

    private fun assertRow(expected: ColorRow, actual: ColorRow, delta: Float = eps) {
        assertEquals(expected.r, actual.r, delta)
        assertEquals(expected.g, actual.g, delta)
        assertEquals(expected.b, actual.b, delta)
    }

    @Test
    fun defaultsAreIdentity() {
        val defaults = DisplayFilterSettings()
        assertFalse(defaults.enabled)
        assertTrue(defaults.isIdentity())
        assertEquals(ColorMatrix.IDENTITY, defaults.matrix())

        // Enabled + default parameters is still the identity filter.
        val enabled = defaults.copy(enabled = true)
        assertTrue(enabled.isIdentity())
        assertEquals(ColorMatrix.IDENTITY, enabled.matrix())
    }

    @Test
    fun disabledIgnoresParameters() {
        val settings = DisplayFilterSettings(
            enabled = false,
            mode = DisplayFilterMode.MONO,
            contrast = 80,
            threshold = 30,
            invert = true,
        )
        assertTrue(settings.isIdentity())
        assertEquals(ColorMatrix.IDENTITY, settings.matrix())
    }

    @Test
    fun normalizationClampsBounds() {
        val low = DisplayFilterSettings(contrast = -100, threshold = 0).normalized()
        assertEquals(-60, low.contrast)
        assertEquals(1, low.threshold)

        val high = DisplayFilterSettings(contrast = 500, threshold = 999).normalized()
        assertEquals(100, high.contrast)
        assertEquals(255, high.threshold)

        assertEquals(DisplayFilterSettings(contrast = -60, threshold = 1), low)
    }

    @Test
    fun originalContrastScalesChannels() {
        // contrast 50 -> gain 1.5; offset = 127.5 - 127.5 * 1.5 = -63.75
        val m = DisplayFilterSettings(enabled = true, contrast = 50).matrix()
        assertRow(ColorRow(1.5f, 0f, 0f), m.red)
        assertRow(ColorRow(0f, 1.5f, 0f), m.green)
        assertRow(ColorRow(0f, 0f, 1.5f), m.blue)
        assertRow(ColorRow(-63.75f, -63.75f, -63.75f), m.offset)
        assertFalse(DisplayFilterSettings(enabled = true, contrast = 50).isIdentity())
    }

    @Test
    fun originalThresholdOffsets() {
        // contrast 0 -> gain 1; threshold 200 -> offset = 127.5 - 199.5 = -72
        val m = DisplayFilterSettings(enabled = true, threshold = 200).matrix()
        assertRow(ColorRow(1f, 0f, 0f), m.red)
        assertRow(ColorRow(0f, 1f, 0f), m.green)
        assertRow(ColorRow(0f, 0f, 1f), m.blue)
        assertRow(ColorRow(-72f, -72f, -72f), m.offset)
    }

    @Test
    fun textBoostsGain() {
        // contrast 0 -> gain 1 * 1.65; offset = 127.5 - 127.5 * 1.65 = -82.875
        val m = DisplayFilterSettings(enabled = true, mode = DisplayFilterMode.TEXT).matrix()
        assertRow(
            ColorRow(
                DisplayFilterSettings.LUMA_R * 1.65f,
                DisplayFilterSettings.LUMA_G * 1.65f,
                DisplayFilterSettings.LUMA_B * 1.65f,
            ),
            m.red,
        )
        assertRow(m.red, m.green)
        assertRow(m.red, m.blue)
        assertRow(ColorRow(-82.875f, -82.875f, -82.875f), m.offset)
    }

    @Test
    fun grayUsesLuminanceWeights() {
        val m = DisplayFilterSettings(enabled = true, mode = DisplayFilterMode.GRAY, threshold = 200).matrix()
        assertRow(
            ColorRow(
                DisplayFilterSettings.LUMA_R,
                DisplayFilterSettings.LUMA_G,
                DisplayFilterSettings.LUMA_B,
            ),
            m.red,
        )
        assertRow(m.red, m.green)
        assertRow(m.red, m.blue)
        assertRow(ColorRow(-72f, -72f, -72f), m.offset)
        assertFalse(DisplayFilterSettings(enabled = true, mode = DisplayFilterMode.GRAY).isIdentity())
    }

    @Test
    fun monoUses255Gain() {
        // threshold 128, gain 255 -> offset = 127.5 - 127.5 * 255 = -32385
        val m = DisplayFilterSettings(enabled = true, mode = DisplayFilterMode.MONO).matrix()
        assertRow(
            ColorRow(
                DisplayFilterSettings.LUMA_R * 255f,
                DisplayFilterSettings.LUMA_G * 255f,
                DisplayFilterSettings.LUMA_B * 255f,
            ),
            m.red,
            delta = 1e-2f,
        )
        assertRow(m.red, m.green, delta = 1e-2f)
        assertRow(m.red, m.blue, delta = 1e-2f)
        assertRow(ColorRow(-32385f, -32385f, -32385f), m.offset, delta = 1e-1f)
        // Shader offset in 0..1 space puts the mid-grey cut at zero.
        assertEquals(-127f, m.normalizedOffset.r, eps)
    }

    @Test
    fun invertNegatesGainAndFlipsOffset() {
        // threshold 100, gain 1 -> offset 127.5 - 99.5 = 28; inverted: gain -1, offset 227
        val m = DisplayFilterSettings(enabled = true, threshold = 100, invert = true).matrix()
        assertRow(ColorRow(-1f, 0f, 0f), m.red)
        assertRow(ColorRow(0f, -1f, 0f), m.green)
        assertRow(ColorRow(0f, 0f, -1f), m.blue)
        assertRow(ColorRow(227f, 227f, 227f), m.offset)

        // TEXT + invert: gain -1.65, offset 255 - (-82.875) = 337.875
        val text = DisplayFilterSettings(enabled = true, mode = DisplayFilterMode.TEXT, invert = true).matrix()
        assertRow(
            ColorRow(-DisplayFilterSettings.LUMA_R * 1.65f, -DisplayFilterSettings.LUMA_G * 1.65f, -DisplayFilterSettings.LUMA_B * 1.65f),
            text.red,
        )
        assertRow(ColorRow(337.875f, 337.875f, 337.875f), text.offset)
    }

    @Test
    fun contrastFloorIsPointFour() {
        // contrast -60 -> gain max(0.4, 0.4) = 0.4
        val m = DisplayFilterSettings(enabled = true, contrast = -60).matrix()
        assertEquals(0.4f, m.red.r, eps)
        assertEquals(0.4f, m.green.g, eps)
        assertEquals(0.4f, m.blue.b, eps)
        // offset = 127.5 - 127.5 * 0.4 = 76.5
        assertRow(ColorRow(76.5f, 76.5f, 76.5f), m.offset)

        // Out-of-range contrast clamps before the gain computation.
        val clamped = DisplayFilterSettings(enabled = true, contrast = -100).matrix()
        assertEquals(0.4f, clamped.red.r, eps)
    }

    @Test
    fun thresholdEndsAreValid() {
        val low = DisplayFilterSettings(enabled = true, threshold = 1).matrix()
        assertEquals(127.5f - 0.5f, low.offset.r, eps)
        val high = DisplayFilterSettings(enabled = true, threshold = 255).matrix()
        assertEquals(127.5f - 254.5f, high.offset.r, eps)
    }

    @Test
    fun modeParsingFallsBackToOriginal() {
        assertEquals(DisplayFilterMode.GRAY, DisplayFilterMode.fromStored("GRAY"))
        assertEquals(DisplayFilterMode.TEXT, DisplayFilterMode.fromStored("TEXT"))
        assertEquals(DisplayFilterMode.MONO, DisplayFilterMode.fromStored("MONO"))
        assertEquals(DisplayFilterMode.ORIGINAL, DisplayFilterMode.fromStored("bogus"))
        assertEquals(DisplayFilterMode.ORIGINAL, DisplayFilterMode.fromStored(""))
    }
}
