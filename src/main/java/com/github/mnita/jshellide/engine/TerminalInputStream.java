package com.github.mnita.jshellide.engine;

import java.io.InputStream;
import java.util.Objects;

/**
 * Replays a fixed text as {@code System.in}, the way a terminal delivers typed input:
 * each {@code read} returns at most one line, and reading past the end returns -1
 * (end of input) instead of blocking.
 *
 * <p>Delivering one line at a time matters for the echo: readers like {@code Scanner} and
 * {@code BufferedReader} ask for up to 8 KB at once, and would otherwise consume (and echo)
 * the whole input on the first read. {@link #available()} returns 0 at line boundaries
 * for the same reason ({@code InputStreamReader} keeps reading while it is positive).
 */
final class TerminalInputStream extends InputStream {

    /** Receives the bytes handed to the program, in the order they are read. */
    interface EchoTarget {
        void echo(byte[] bytes, int offset, int length);
    }

    private final byte[] data;
    private final EchoTarget echo;
    private int pos = 0;

    TerminalInputStream(byte[] data, EchoTarget echo) {
        this.data = Objects.requireNonNull(data);
        this.echo = echo;
    }

    @Override
    public synchronized int read() {
        if (pos >= data.length) {
            return -1;
        }
        int b = data[pos] & 0xFF;
        echo(pos, 1);
        pos++;
        return b;
    }

    @Override
    public synchronized int read(byte[] buf, int off, int len) {
        Objects.checkFromIndexSize(off, len, buf.length);
        if (len == 0) {
            return 0;
        }
        if (pos >= data.length) {
            return -1;
        }
        int n = Math.min(len, lineEnd(pos) - pos);
        System.arraycopy(data, pos, buf, off, n);
        echo(pos, n);
        pos += n;
        return n;
    }

    @Override
    public synchronized int available() {
        if (pos >= data.length || pos == 0 || data[pos - 1] == '\n') {
            // Nothing "typed" yet for the next line
            return 0;
        }
        return lineEnd(pos) - pos;
    }

    @Override
    public synchronized long skip(long n) {
        if (n <= 0 || pos >= data.length) {
            return 0;
        }
        int count = (int) Math.min(n, lineEnd(pos) - pos);
        echo(pos, count);
        pos += count;
        return count;
    }

    /** Offset just after the '\n' that ends the line containing {@code from}, or the data end. */
    private int lineEnd(int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == '\n') {
                return i + 1;
            }
        }
        return data.length;
    }

    private void echo(int offset, int length) {
        if (echo != null && length > 0) {
            echo.echo(data, offset, length);
        }
    }
}
