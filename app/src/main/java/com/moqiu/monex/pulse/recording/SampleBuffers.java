package com.moqiu.monex.pulse.recording;

import java.nio.ByteBuffer;

/** Session-local. The producer transfers exclusive ownership to the writer queue. */
final class SampleBuffers {
    private static final int MAX_BUFFER = 512 * 1024;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private final ByteBuffer[] free = new ByteBuffer[32];
    private int count, bytes;

    private synchronized ByteBuffer take(int capacity) {
        int match = -1;
        for (int i = count - 1; i >= 0; i--) {
            int available = free[i].capacity();
            if (available == capacity) {
                match = i;
                break;
            }
            // Adjacent size class only. Keep large video buffers available for keyframes.
            if (available == 2 * capacity) match = i;
        }
        if (match < 0) return null;
        ByteBuffer buffer = free[match];
        free[match] = free[--count];
        free[count] = null;
        bytes -= buffer.capacity();
        return buffer;
    }

    ByteBuffer copy(ByteBuffer src, int offset, int size) {
        // MediaCodec owns src until releaseOutputBuffer. Leave its position and limit intact.
        if (size <= 0 || offset < 0 || offset > src.limit() - size)
            throw new IllegalArgumentException("Invalid codec sample range");
        int capacity = size > MAX_BUFFER ? size : Math.max(512, Integer.highestOneBit(size - 1) << 1);
        ByteBuffer dst = size > MAX_BUFFER ? null : take(capacity);
        if (dst == null) dst = ByteBuffer.allocateDirect(capacity);
        dst.clear();
        int position = src.position(), limit = src.limit();
        try {
            src.limit(offset + size).position(offset);
            dst.put(src).flip();
            return dst;
        } finally {
            src.limit(limit).position(position);
        }
    }

    synchronized void recycle(ByteBuffer buffer) {
        int capacity = buffer.capacity();
        if (capacity > MAX_BUFFER || count == free.length || bytes + capacity > MAX_BYTES) return;
        free[count++] = buffer;
        bytes += capacity;
    }

    synchronized void clear() {
        while (count > 0) free[--count] = null;
        bytes = 0;
    }
}
