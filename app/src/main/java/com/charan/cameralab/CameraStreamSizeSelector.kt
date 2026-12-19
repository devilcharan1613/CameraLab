package com.charan.cameralab

import android.util.Size

/**
 * Chooses conservative stream sizes from the sizes advertised by Camera2.
 * These helpers are pure so their decisions can be verified with JVM tests.
 */
internal object CameraStreamSizeSelector {
    private const val MAX_PREVIEW_WIDTH = 1920
    private const val MAX_PREVIEW_HEIGHT = 1080
    private const val TARGET_PREVIEW_WIDTH = 1280
    private const val TARGET_PREVIEW_HEIGHT = 720
    private const val MAX_JPEG_PIXELS = 12_000_000L

    fun choosePreviewSize(sizes: Collection<Size>): Size {
        require(sizes.isNotEmpty()) { "Camera reported no SurfaceTexture preview sizes." }

        return sizes
            .filter { it.width <= MAX_PREVIEW_WIDTH && it.height <= MAX_PREVIEW_HEIGHT }
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: sizes.minByOrNull {
                kotlin.math.abs(it.width - TARGET_PREVIEW_WIDTH) +
                    kotlin.math.abs(it.height - TARGET_PREVIEW_HEIGHT)
            }!!
    }

    fun chooseJpegSize(sizes: Collection<Size>): Size? {
        if (sizes.isEmpty()) return null

        return sizes
            .filter { it.width.toLong() * it.height.toLong() <= MAX_JPEG_PIXELS }
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: sizes.minByOrNull { it.width.toLong() * it.height.toLong() }
    }
}
