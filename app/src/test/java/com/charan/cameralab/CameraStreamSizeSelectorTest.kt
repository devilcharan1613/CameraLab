package com.charan.cameralab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CameraStreamSizeSelectorTest {
    @Test
    fun previewPrefersLargestAdvertisedSizeWithinFullHd() {
        val selected = CameraStreamSizeSelector.choosePreviewCameraStreamSize(
            listOf(
                CameraStreamSize(640, 480),
                CameraStreamSize(1280, 720),
                CameraStreamSize(1920, 1080),
                CameraStreamSize(3840, 2160)
            )
        )

        assertEquals(CameraStreamSize(1920, 1080), selected)
    }

    @Test
    fun previewFallsBackToSizeClosestTo720pWhenAllSizesExceedFullHd() {
        val selected = CameraStreamSizeSelector.choosePreviewCameraStreamSize(
            listOf(CameraStreamSize(2048, 1536), CameraStreamSize(1600, 1200), CameraStreamSize(2560, 1440))
        )

        assertEquals(CameraStreamSize(1600, 1200), selected)
    }

    @Test
    fun previewRejectsAnEmptyAdvertisedSizeList() {
        assertThrows(IllegalArgumentException::class.java) {
            CameraStreamSizeSelector.choosePreviewCameraStreamSize(emptyList())
        }
    }

    @Test
    fun jpegPrefersLargestSizeAtOrBelowTwelveMegapixels() {
        val selected = CameraStreamSizeSelector.chooseJpegCameraStreamSize(
            listOf(CameraStreamSize(1920, 1080), CameraStreamSize(3000, 2000), CameraStreamSize(4000, 3000), CameraStreamSize(4032, 3024))
        )

        assertEquals(CameraStreamSize(4000, 3000), selected)
    }

    @Test
    fun jpegFallsBackToSmallestSizeWhenAllSizesExceedLimit() {
        val selected = CameraStreamSizeSelector.chooseJpegCameraStreamSize(
            listOf(CameraStreamSize(6000, 4000), CameraStreamSize(5000, 4000))
        )

        assertEquals(CameraStreamSize(5000, 4000), selected)
    }

    @Test
    fun jpegReturnsNullWhenNoJpegSizesAreAdvertised() {
        assertNull(CameraStreamSizeSelector.chooseJpegCameraStreamSize(emptyList()))
    }
}
