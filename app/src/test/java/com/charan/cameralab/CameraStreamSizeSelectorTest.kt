package com.charan.cameralab

import android.util.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CameraStreamSizeSelectorTest {
    @Test
    fun previewPrefersLargestAdvertisedSizeWithinFullHd() {
        val selected = CameraStreamSizeSelector.choosePreviewSize(
            listOf(
                Size(640, 480),
                Size(1280, 720),
                Size(1920, 1080),
                Size(3840, 2160)
            )
        )

        assertEquals(Size(1920, 1080), selected)
    }

    @Test
    fun previewFallsBackToSizeClosestTo720pWhenAllSizesExceedFullHd() {
        val selected = CameraStreamSizeSelector.choosePreviewSize(
            listOf(Size(2048, 1536), Size(1600, 1200), Size(2560, 1440))
        )

        assertEquals(Size(1600, 1200), selected)
    }

    @Test
    fun previewRejectsAnEmptyAdvertisedSizeList() {
        assertThrows(IllegalArgumentException::class.java) {
            CameraStreamSizeSelector.choosePreviewSize(emptyList())
        }
    }

    @Test
    fun jpegPrefersLargestSizeAtOrBelowTwelveMegapixels() {
        val selected = CameraStreamSizeSelector.chooseJpegSize(
            listOf(Size(1920, 1080), Size(3000, 2000), Size(4000, 3000), Size(4032, 3024))
        )

        assertEquals(Size(4000, 3000), selected)
    }

    @Test
    fun jpegFallsBackToSmallestSizeWhenAllSizesExceedLimit() {
        val selected = CameraStreamSizeSelector.chooseJpegSize(
            listOf(Size(6000, 4000), Size(5000, 4000))
        )

        assertEquals(Size(5000, 4000), selected)
    }

    @Test
    fun jpegReturnsNullWhenNoJpegSizesAreAdvertised() {
        assertNull(CameraStreamSizeSelector.chooseJpegSize(emptyList()))
    }
}
