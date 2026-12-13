package com.moqiu.monex.pulse.device

import com.moqiu.monex.pulse.domain.PixelSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayReadingsTest {
    @Test
    fun initialValuesUseOnlyPhysicalWindowManagerLines() {
        assertEquals(PixelSize(1440, 3120), parseOriginalSize("Physical size: 1440x3120\r\nOverride size: 1080x2340"))
        assertEquals(560, parseOriginalDensity("Physical density: 560\nOverride density: 420"))
        assertNull(parseOriginalSize("Override size: 1080x2340"))
        assertNull(parseOriginalDensity("Override density: 420"))
    }

    @Test
    fun malformedWindowManagerValuesStayUnavailable() {
        assertNull(parseOriginalSize("Physical size: 0x2340"))
        assertNull(parseOriginalSize("Physical size: 2147483648x2340"))
        assertNull(parseOriginalDensity("SecurityException: denied"))
        assertNull(parseOriginalDensity("Physical density: 0"))
    }

    @Test
    fun displayDecimalOmitsTrailingZeroesAndDecimalPoint() {
        assertEquals("60", 59.999f.decimal())
        assertEquals("59.94", 59.94f.decimal())
        assertEquals("-1.5", (-1.5f).decimal())
    }
}
