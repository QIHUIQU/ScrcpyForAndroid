package io.github.miuzarte.scrcpyforandroid.scrcpy

import kotlin.math.roundToInt

/**
 * ViewportFit
 *
 * Pure viewport math shared by touch handling and covered by JVM unit tests.
 * Deliberately free of Android/Compose dependencies.
 */
object ViewportFit {
    data class ContentBounds(
        val width: Float,
        val height: Float,
        val left: Float,
        val top: Float,
    )

    fun sessionAspectOf(width: Int, height: Int): Float =
        if (height == 0) 16f / 9f else width.toFloat() / height.toFloat()

    /**
     * Bounds of the displayed video content inside a container of the given size.
     *
     * - [stretch] = true (stretch-fill mode): content fills the whole container
     *   (non-uniform scaling), bounds = the container itself.
     * - [stretch] = false (keep-aspect): content is fitted by aspect ratio and
     *   centered, bounds = the letterboxed content area.
     */
    fun contentBounds(
        containerWidth: Float,
        containerHeight: Float,
        sessionAspect: Float,
        stretch: Boolean,
    ): ContentBounds =
        if (stretch) ContentBounds(containerWidth, containerHeight, 0f, 0f)
        else fitBounds(containerWidth, containerHeight, sessionAspect)

    /** Four-mode viewport fit (InkPilot 画面适配): FIT / EXPAND / CROP / PIXEL. */
    fun contentBounds(
        containerWidth: Float,
        containerHeight: Float,
        sessionAspect: Float,
        mode: ViewportMode,
        videoWidth: Int = 0,
        videoHeight: Int = 0,
    ): ContentBounds = when (mode) {
        ViewportMode.EXPAND -> ContentBounds(containerWidth, containerHeight, 0f, 0f)
        ViewportMode.FIT -> fitBounds(containerWidth, containerHeight, sessionAspect)
        ViewportMode.CROP -> coverBounds(containerWidth, containerHeight, sessionAspect)
        ViewportMode.PIXEL -> {
            if (videoWidth > 0 && videoHeight > 0) {
                ContentBounds(
                    videoWidth.toFloat(),
                    videoHeight.toFloat(),
                    (containerWidth - videoWidth) / 2f,
                    (containerHeight - videoHeight) / 2f,
                )
            } else {
                fitBounds(containerWidth, containerHeight, sessionAspect)
            }
        }
    }

    private fun fitBounds(
        containerWidth: Float,
        containerHeight: Float,
        sessionAspect: Float,
    ): ContentBounds {
        val containerAspect = containerWidth / containerHeight
        val contentWidth: Float
        val contentHeight: Float
        if (sessionAspect > containerAspect) {
            contentWidth = containerWidth
            contentHeight = containerWidth / sessionAspect
        } else {
            contentHeight = containerHeight
            contentWidth = containerHeight * sessionAspect
        }
        return ContentBounds(
            contentWidth,
            contentHeight,
            (containerWidth - contentWidth) / 2f,
            (containerHeight - contentHeight) / 2f,
        )
    }

    private fun coverBounds(
        containerWidth: Float,
        containerHeight: Float,
        sessionAspect: Float,
    ): ContentBounds {
        val containerAspect = containerWidth / containerHeight
        val contentWidth: Float
        val contentHeight: Float
        if (sessionAspect > containerAspect) {
            contentHeight = containerHeight
            contentWidth = containerHeight * sessionAspect
        } else {
            contentWidth = containerWidth
            contentHeight = containerWidth / sessionAspect
        }
        return ContentBounds(
            contentWidth,
            contentHeight,
            (containerWidth - contentWidth) / 2f,
            (containerHeight - contentHeight) / 2f,
        )
    }

    /**
     * Same transform as the EGL viewport: pan is a fraction of the unscaled video box.
     * 平移/钳制模型移植自 Axixi2233/moonlight-android 的
     * `app/src/main/java/com/limelight/ui/video/VideoZoomController.java`
     * （clampPanToVideoBounds / mapPointToNormalizedVideo，此处以中心枢轴改写）。
     */
    fun zoomedBounds(bounds: ContentBounds, scale: Float, panX: Float, panY: Float): ContentBounds =
        ContentBounds(
            bounds.width * scale, bounds.height * scale,
            bounds.left + bounds.width * ((1f - scale) / 2f + panX),
            bounds.top + bounds.height * ((1f - scale) / 2f + panY),
        )

    /** Pan limit = ±(scale-1)/2 per axis (centered pivot): the scaled content always covers the container. */
    fun clampPan(pan: Float, scale: Float): Float =
        pan.coerceIn(-(scale - 1f).coerceAtLeast(0f) / 2f, (scale - 1f).coerceAtLeast(0f) / 2f)

    /** Map a raw position inside [bounds] to device coordinates (0..width-1, 0..height-1). */
    fun mapToDevice(
        rawX: Float,
        rawY: Float,
        bounds: ContentBounds,
        deviceWidth: Int,
        deviceHeight: Int,
    ): Pair<Int, Int> {
        val normalizedX = ((rawX - bounds.left) / bounds.width).coerceIn(0f, 1f)
        val normalizedY = ((rawY - bounds.top) / bounds.height).coerceIn(0f, 1f)
        val x = (normalizedX * (deviceWidth - 1).coerceAtLeast(0)).roundToInt()
            .coerceIn(0, (deviceWidth - 1).coerceAtLeast(0))
        val y = (normalizedY * (deviceHeight - 1).coerceAtLeast(0)).roundToInt()
            .coerceIn(0, (deviceHeight - 1).coerceAtLeast(0))
        return x to y
    }
}
