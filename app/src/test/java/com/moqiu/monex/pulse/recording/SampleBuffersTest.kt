package com.moqiu.monex.pulse.recording

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class SampleBuffersTest {
    @Test fun neighboringSizeReusesStorageWithExactPayloadLength() {
        val pool = SampleBuffers()
        val source = ByteBuffer.allocate(2048)
        val large = pool.copy(source, 0, 1800)
        pool.recycle(large)
        val medium = pool.copy(source, 0, 975)
        assertSame(large, medium)
        assertEquals(975, medium.remaining())
        pool.recycle(medium)
        val small = pool.copy(source, 0, 480)
        assertNotSame(large, small)
    }

    @Test fun rangesAreIsolatedEvenWhenTheCodecReusesItsOutput() {
        val pool = SampleBuffers()
        val src = ByteBuffer.allocateDirect(32).apply {
            repeat(32) { put(it.toByte()) }
            flip()
            position(3)
            limit(22)
        }
        val first = pool.copy(src.asReadOnlyBuffer(), 4, 15)
        val second = pool.copy(src, 5, 2)
        assertNotSame(first, second)
        assertEquals(3, src.position())
        assertEquals(22, src.limit())
        src.put(5, 77)
        assertEquals(5, first.get(1).toInt())
        assertEquals(5, second.get().toInt())
        pool.recycle(first)
        val third = pool.copy(src, 5, 1)
        assertSame(first, third)
        assertEquals(1, third.remaining())
        assertEquals(77, third.get().toInt())
        assertThrows(IllegalArgumentException::class.java) { pool.copy(src, 8, 15) }
    }

    @Test fun freeListIsBoundedByBytesAndCountAndSkipsOversizeFrames() {
        for ((size, count, kept) in listOf(Triple(20, 40, 32), Triple(524288, 8, 4), Triple(524289, 2, 0))) {
            val src = ByteBuffer.allocate(size)
            val pool = SampleBuffers()
            val owned = List(count) { pool.copy(src, 0, size) }
            owned.forEach(pool::recycle)
            val next = List(count) { pool.copy(src, 0, size) }
            assertEquals(kept, next.count { b -> owned.any { it === b } })
            next.forEach(pool::recycle)
            pool.clear()
            val fresh = pool.copy(src, 0, size)
            assertTrue(next.none { it === fresh })
        }
    }
}
