package com.yt.ai.infrastructure.transport.as2;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 严格限制最大可读取字节数的流包装器，用于流式落盘和解压炸弹拦截。
 */
public final class BoundedInputStream extends FilterInputStream {

    public static final class PayloadTooLargeException extends IOException {
        private final long maxBytes;

        public PayloadTooLargeException(long maxBytes) {
            super("Stream exceeded maximum allowed bytes: " + maxBytes);
            this.maxBytes = maxBytes;
        }

        public long maxBytes() {
            return maxBytes;
        }
    }

    private final long maxBytes;
    private long count;

    public BoundedInputStream(InputStream in, long maxBytes) {
        super(in);
        if (maxBytes < 1) {
            throw new IllegalArgumentException("maxBytes must be >= 1");
        }
        this.maxBytes = maxBytes;
    }

    public long bytesRead() {
        return count;
    }

    @Override
    public int read() throws IOException {
        int b = super.read();
        if (b != -1) {
            increment(1);
        }
        return b;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        int n = super.read(b, off, len);
        if (n > 0) {
            increment(n);
        }
        return n;
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = super.skip(n);
        if (skipped > 0) {
            increment(skipped);
        }
        return skipped;
    }

    private void increment(long n) throws PayloadTooLargeException {
        count += n;
        if (count > maxBytes) {
            throw new PayloadTooLargeException(maxBytes);
        }
    }
}
