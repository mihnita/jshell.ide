package com.github.mnita.jshellide.engine;

import com.github.mnita.jshellide.engine.JShellEngine.OutputPart;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Captures a snippet's standard output, interleaved with the echo of the standard input
 * it consumed, and remembers which bytes came from the input so they can be styled.
 */
final class StdoutCapture extends ByteArrayOutputStream implements TerminalInputStream.EchoTarget {

    /** Byte ranges [start, end) of echoed input, in order, adjacent ranges merged. */
    private final List<int[]> inputRanges = new ArrayList<>();

    @Override
    public synchronized void echo(byte[] bytes, int offset, int length) {
        int start = count;
        write(bytes, offset, length);
        if (!inputRanges.isEmpty() && inputRanges.get(inputRanges.size() - 1)[1] == start) {
            // Merging keeps multi-byte characters read one byte at a time in one range
            inputRanges.get(inputRanges.size() - 1)[1] = count;
        } else {
            inputRanges.add(new int[] {start, count});
        }
    }

    @Override
    public synchronized void reset() {
        super.reset();
        inputRanges.clear();
    }

    /** The captured text split into output and echoed-input parts. */
    synchronized List<OutputPart> parts() {
        List<OutputPart> parts = new ArrayList<>();
        int pos = 0;
        for (int[] range : inputRanges) {
            addPart(parts, pos, range[0], false);
            addPart(parts, range[0], range[1], true);
            pos = range[1];
        }
        addPart(parts, pos, count, false);
        return parts;
    }

    private void addPart(List<OutputPart> parts, int start, int end, boolean input) {
        if (end > start) {
            parts.add(new OutputPart(new String(buf, start, end - start, StandardCharsets.UTF_8), input));
        }
    }
}
