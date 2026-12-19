package com.charan.cameralab

/**
 * Pure image dimensions so stream-selection decisions can be JVM tested without Android stubs.
 */
internal data class CameraStreamSize(val width: Int, val height: Int) {
    val pixelCount: Long get() = width.toLong() * height.toLong()
}

/**
 * Chooses conservative stream sizes from the sizes advertised by Camera2.
 */
internal object CameraStreamSizeSelector {
    private const val MAX_PREVIEW_WIDTH = 1920
    private const val MAX_PREVIEW_HEIGHT = 1080
    private const val TARGET_PREVIEW_WIDTH = 1280
    private const val TARGET_PREVIEW_HEIGHT = 720
    private const val MAX_JPEG_PIXELS = 12_000_000L

    fun choosePreviewSize(sizes: Collection<CameraStreamSize>): CameraStreamSize {
        require(sizes.isNotEmpty()) { "Camera reported no SurfaceTexture preview sizes." }

        return sizes
            .filter { it.width <= MAX_PREVIEW_WIDTH && it.height <= MAX_PREVIEW_HEIGHT }
            .maxByOrNull { it.pixelCount }
            ?: sizes.minByOrNull {
                kotlin.math.abs(it.width - TARGET_PREVIEW_WIDTH) +
                    kotlin.math.abs(it.height - TARGET_PREVIEW_HEIGHT)
            }!!
    }

    fun chooseJpegSize(sizes: Collection<CameraStreamSize>): CameraStreamSize? {
        if (sizes.isEmpty()) return null

        return sizes
            .filter { it.pixelCount <= MAX_JPEG_PIXELS }
            .maxByOrNull { it.pixelCount }
            ?: sizes.minByOrNull { it.pixelCount }
    }
}
