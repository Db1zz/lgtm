package com.example.lgtmapp.service;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

class LimitedOutputStream extends OutputStream {
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final long limit;
    private volatile boolean exceeded;

    LimitedOutputStream(final long limit) {
        this.limit = limit;
    }

    @Override
    public void write(final int b) {
        write(new byte[]{(byte) b}, 0, 1);
    }

    @Override
    public void write(final byte[] bytes, final int offset, final int length) {
        if (length > limit - buffer.size()) {
            exceeded = true;
            // Unchecked so that WASI does not turn it into an error code the program could ignore.
            throw new IllegalStateException("Output limit exceeded");
        }
        buffer.write(bytes, offset, length);
    }

    boolean isExceeded() {
        return exceeded;
    }

    String content() {
        return buffer.toString(StandardCharsets.UTF_8);
    }
}
