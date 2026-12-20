package io.github.miuzarte.scrcpyforandroid.scrcpy

/** Four display-fit modes ported from InkPilot's 画面适配. */
enum class ViewportMode(val id: String) {
    FIT("fit"),
    EXPAND("expand"),
    CROP("crop"),
    PIXEL("pixel");

    companion object {
        fun fromStored(value: String?): ViewportMode =
            entries.firstOrNull { it.id == value } ?: EXPAND
    }
}
