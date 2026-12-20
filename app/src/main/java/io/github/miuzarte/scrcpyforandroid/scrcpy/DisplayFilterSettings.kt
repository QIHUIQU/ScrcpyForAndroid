package io.github.miuzarte.scrcpyforandroid.scrcpy

import kotlin.math.max

/** Contrast modes matching InkPilot's InkDisplay. */
enum class DisplayFilterMode {
    ORIGINAL,
    GRAY,
    TEXT,
    MONO;

    companion object {
        fun fromStored(value: String): DisplayFilterMode =
            entries.firstOrNull { it.name == value } ?: ORIGINAL
    }
}

/** One colour-matrix row (applied to RGB) or a 3-channel offset. */
data class ColorRow(val r: Float, val g: Float, val b: Float) {
    operator fun times(scale: Float) = ColorRow(r * scale, g * scale, b * scale)
}

/**
 * A 3x3 colour matrix with a per-channel offset, in InkDisplay's 0..255 colour space:
 * `out = rows * in + offset`.
 *
 * [normalizedOffset] rescales the offset to the 0..1 colour space of the EGL shader
 * (row coefficients are scale invariant).
 */
data class ColorMatrix(
    val red: ColorRow,
    val green: ColorRow,
    val blue: ColorRow,
    val offset: ColorRow,
) {
    val normalizedOffset: ColorRow
        get() = offset * (1f / 255f)

    companion object {
        val IDENTITY = ColorMatrix(
            red = ColorRow(1f, 0f, 0f),
            green = ColorRow(0f, 1f, 0f),
            blue = ColorRow(0f, 0f, 1f),
            offset = ColorRow(0f, 0f, 0f),
        )
    }
}

/**
 * Pure display-filter settings, equivalent to InkPilot's InkDisplay:
 * - contrast [-60, 100]: `gain = max(0.4, 1 + contrast / 100)`, TEXT additionally x1.65,
 *   MONO uses 255;
 * - threshold [1, 255] (higher darkens): `offset = 127.5 - (threshold - 0.5) * gain`;
 * - invert: `gain = -gain`, `offset = 255 - offset`;
 * - ORIGINAL uses diagonal gain, GRAY/TEXT/MONO use luminance weights
 *   0.2126 / 0.7152 / 0.0722.
 *
 * Defaults (ORIGINAL, contrast 0, threshold 128, no invert) are the identity filter.
 */
data class DisplayFilterSettings(
    val enabled: Boolean = false,
    val mode: DisplayFilterMode = DisplayFilterMode.ORIGINAL,
    val contrast: Int = 0,
    val threshold: Int = DEFAULT_THRESHOLD,
    val invert: Boolean = false,
) {
    fun normalized(): DisplayFilterSettings = copy(
        contrast = contrast.coerceIn(MIN_CONTRAST, MAX_CONTRAST),
        threshold = threshold.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD),
    )

    /** Shader matrix; identity when disabled. Offset is in 0..255 space. */
    fun matrix(): ColorMatrix {
        if (!enabled) return ColorMatrix.IDENTITY
        val s = normalized()
        var gain = max(MIN_GAIN, 1f + s.contrast / 100f)
        if (s.mode == DisplayFilterMode.TEXT) gain *= TEXT_GAIN
        if (s.mode == DisplayFilterMode.MONO) gain = MONO_GAIN
        var offset = 127.5f - (s.threshold - 0.5f) * gain
        if (s.invert) {
            gain = -gain
            offset = 255f - offset
        }
        val offsetRow = ColorRow(offset, offset, offset)
        if (s.mode == DisplayFilterMode.ORIGINAL) {
            return ColorMatrix(
                red = ColorRow(gain, 0f, 0f),
                green = ColorRow(0f, gain, 0f),
                blue = ColorRow(0f, 0f, gain),
                offset = offsetRow,
            )
        }
        val lumaRow = ColorRow(LUMA_R * gain, LUMA_G * gain, LUMA_B * gain)
        return ColorMatrix(
            red = lumaRow,
            green = lumaRow,
            blue = lumaRow,
            offset = offsetRow,
        )
    }

    fun isIdentity(): Boolean = matrix() == ColorMatrix.IDENTITY

    companion object {
        const val MIN_CONTRAST = -60
        const val MAX_CONTRAST = 100
        const val MIN_THRESHOLD = 1
        const val MAX_THRESHOLD = 255
        const val DEFAULT_THRESHOLD = 128
        const val MIN_GAIN = 0.4f
        const val TEXT_GAIN = 1.65f
        const val MONO_GAIN = 255f
        const val LUMA_R = 0.2126f
        const val LUMA_G = 0.7152f
        const val LUMA_B = 0.0722f
        val DEFAULT = DisplayFilterSettings()
    }
}
