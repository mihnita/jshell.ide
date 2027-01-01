package com.github.mnita.jshellide.engine;

import com.github.mnita.jshellide.maven.MavenDependencyResolver;
import com.github.mnita.jshellide.maven.MavenDependencyResolver.DepsDirective;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import jdk.jshell.Diag;
import jdk.jshell.EvalException;
import jdk.jshell.JShell;
import jdk.jshell.JShellException;
import jdk.jshell.Snippet;
import jdk.jshell.SnippetEvent;
import jdk.jshell.SourceCodeAnalysis;
import jdk.jshell.SourceCodeAnalysis.CompletionInfo;
import jdk.jshell.SourceCodeAnalysis.Completeness;
import jdk.jshell.SourceCodeAnalysis.Suggestion;
import jdk.jshell.UnresolvedReferenceException;

/**
 * Wrapper around {@link jdk.jshell.JShell} and {@link jdk.jshell.SourceCodeAnalysis}
 * supporting scratchpad-style evaluation, diagnostic offset calculation, and
 * context-aware auto-completion.
 */
public class JShellEngine implements AutoCloseable {

    /** Represents a compiler diagnostic mapped to full document offsets. */
    public static final class DiagnosticItem {
        private final int startOffset;
        private final int endOffset;
        private final int positionOffset;
        private final String message;
        private final boolean error;

        public DiagnosticItem(
                int startOffset, int endOffset, int positionOffset, String message, boolean error) {
            this.startOffset = Math.max(0, startOffset);
            this.endOffset = Math.max(this.startOffset, endOffset);
            this.positionOffset = Math.max(0, positionOffset);
            this.message = message != null ? message : "";
            this.error = error;
        }

        public int getStartOffset() {
            return startOffset;
        }

        public int getEndOffset() {
            return endOffset;
        }

        public int getPositionOffset() {
            return positionOffset;
        }

        public String getMessage() {
            return message;
        }

        public boolean isError() {
            return error;
        }
    }

    /** Represents the result of evaluating a single snippet in the editor. */
    public static final class SnippetResult {
        private final String source;
        private final int startOffset;
        private final int endOffset;
        private final Snippet.Status status;
        private final String value;
        private final String stdout;
        private final List<OutputPart> stdoutParts;
        private final String stderr;
        private final String exceptionMessage;
        private final List<DiagnosticItem> diagnostics;

        public SnippetResult(
                String source,
                int startOffset,
                int endOffset,
                Snippet.Status status,
                String value,
                String stdout,
                String stderr,
                String exceptionMessage,
                List<DiagnosticItem> diagnostics) {
            this(source, startOffset, endOffset, status, value, OutputPart.listOf(stdout),
                    stderr, exceptionMessage, diagnostics);
        }

        /**
         * @param stdoutParts the standard output, with the echo of the consumed standard input
         */
        public SnippetResult(
                String source,
                int startOffset,
                int endOffset,
                Snippet.Status status,
                String value,
                List<OutputPart> stdoutParts,
                String stderr,
                String exceptionMessage,
                List<DiagnosticItem> diagnostics) {
            this.stdoutParts = List.copyOf(stdoutParts);
            String stdout = OutputPart.join(this.stdoutParts);
            this.source = source;
            this.startOffset = startOffset;
            this.endOffset = endOffset;
            this.status = status;
            this.value = value;
            this.stdout = stdout;
            this.stderr = stderr;
            this.exceptionMessage = exceptionMessage;
            this.diagnostics = Collections.unmodifiableList(new ArrayList<>(diagnostics));
        }

        public String getSource() {
            return source;
        }

        public int getStartOffset() {
            return startOffset;
        }

        public int getEndOffset() {
            return endOffset;
        }

        public Snippet.Status getStatus() {
            return status;
        }

        public String getValue() {
            return value;
        }

        /** The standard output, including the echo of the standard input the snippet read. */
        public String getStdout() {
            return stdout;
        }

        /** {@link #getStdout()} split into output and echoed-input parts. */
        public List<OutputPart> getStdoutParts() {
            return stdoutParts;
        }

        public String getStderr() {
            return stderr;
        }

        public String getExceptionMessage() {
            return exceptionMessage;
        }

        public List<DiagnosticItem> getDiagnostics() {
            return diagnostics;
        }
    }

    /**
     * A piece of a snippet's standard output: either text the snippet printed, or the echo of
     * standard input it read ({@code input == true}), in the order they happened.
     */
    public record OutputPart(String text, boolean input) {
        public OutputPart {
            text = text != null ? text : "";
        }

        static List<OutputPart> listOf(String stdout) {
            return stdout == null || stdout.isEmpty()
                    ? List.of()
                    : List.of(new OutputPart(stdout, false));
        }

        static String join(List<OutputPart> parts) {
            StringBuilder sb = new StringBuilder();
            for (OutputPart part : parts) {
                sb.append(part.text());
            }
            return sb.toString();
        }
    }

    /** Classification of a problem reported during evaluation. */
    public enum ProblemKind {
        ERROR("ERROR"),
        WARNING("WARNING"),
        EXCEPTION("EXCEPTION");

        private final String label;

        ProblemKind(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    /** Represents a single structured problem (compiler error, dependency error, exception, etc.). */
    public static final class ProblemItem {
        private final ProblemKind kind;
        private final String message;

        public ProblemItem(ProblemKind kind, String message) {
            this.kind = kind != null ? kind : ProblemKind.ERROR;
            this.message = message != null ? message : "";
        }

        public ProblemKind getKind() {
            return kind;
        }

        public String getMessage() {
            return message;
        }
    }

    /** Structured evaluation output record for one directive or snippet. */
    public static final class OutputEntry {
        private final String sourceLabel;
        private final String sourceSummary;
        private final String stdout;
        private final List<OutputPart> stdoutParts;
        private final String stderr;
        private final String value;
        private final List<ProblemItem> problems;

        public OutputEntry(
                String sourceLabel,
                String sourceSummary,
                String stdout,
                String stderr,
                String value,
                List<ProblemItem> problems) {
            this(sourceLabel, sourceSummary, OutputPart.listOf(stdout), stderr, value, problems);
        }

        public OutputEntry(
                String sourceLabel,
                String sourceSummary,
                List<OutputPart> stdoutParts,
                String stderr,
                String value,
                List<ProblemItem> problems) {
            this.sourceLabel = sourceLabel != null ? sourceLabel : "";
            this.sourceSummary = sourceSummary != null ? sourceSummary : "";
            this.stdoutParts = stdoutParts != null ? List.copyOf(stdoutParts) : List.of();
            this.stdout = OutputPart.join(this.stdoutParts);
            this.stderr = stderr != null ? stderr : "";
            this.value = value;
            this.problems = problems != null
                    ? Collections.unmodifiableList(new ArrayList<>(problems))
                    : Collections.emptyList();
        }

        public String getSourceLabel() {
            return sourceLabel;
        }

        public String getSourceSummary() {
            return sourceSummary;
        }

        public String getHeaderText() {
            return "[" + sourceLabel + "] " + sourceSummary;
        }

        public String getStdout() {
            return stdout;
        }

        public List<OutputPart> getStdoutParts() {
            return stdoutParts;
        }

        public String getStderr() {
            return stderr;
        }

        public String getValue() {
            return value;
        }

        public List<ProblemItem> getProblems() {
            return problems;
        }

        public boolean hasProblems() {
            return !problems.isEmpty();
        }
    }

    /** Visual category for a character span in rendered evaluation output. */
    public enum OutputStyleKind {
        HEADER,
        STDOUT,
        /** Echo of the standard input read by the snippet. */
        STDIN,
        STDERR,
        VALUE,
        PROBLEM
    }

    /** Styled character range within {@link RenderedOutput}. */
    public static final class OutputSpan {
        private final int start;
        private final int length;
        private final OutputStyleKind kind;

        public OutputSpan(int start, int length, OutputStyleKind kind) {
            this.start = start;
            this.length = length;
            this.kind = kind;
        }

        public int getStart() {
            return start;
        }

        public int getLength() {
            return length;
        }

        public OutputStyleKind getKind() {
            return kind;
        }
    }

    /** Rendered output text paired with structured style spans. */
    public static final class RenderedOutput {
        private final String text;
        private final List<OutputSpan> spans;

        public RenderedOutput(String text, List<OutputSpan> spans) {
            this.text = text != null ? text : "";
            this.spans = spans != null
                    ? Collections.unmodifiableList(new ArrayList<>(spans))
                    : Collections.emptyList();
        }

        public String getText() {
            return text;
        }

        public List<OutputSpan> getSpans() {
            return spans;
        }
    }

    /** Aggregate result of evaluating the entire editor content. */
    public static final class EvaluationResult {
        private final List<SnippetResult> snippetResults;
        private final List<DiagnosticItem> diagnostics;
        private final List<OutputEntry> outputEntries;
        private final long durationMillis;

        public EvaluationResult(
                List<SnippetResult> snippetResults,
                List<DiagnosticItem> diagnostics,
                List<OutputEntry> outputEntries,
                long durationMillis) {
            this.snippetResults = Collections.unmodifiableList(new ArrayList<>(snippetResults));
            this.diagnostics = Collections.unmodifiableList(new ArrayList<>(diagnostics));
            this.outputEntries = Collections.unmodifiableList(new ArrayList<>(outputEntries));
            this.durationMillis = durationMillis;
        }

        public List<SnippetResult> getSnippetResults() {
            return snippetResults;
        }

        public List<DiagnosticItem> getDiagnostics() {
            return diagnostics;
        }

        public List<OutputEntry> getOutputEntries() {
            return outputEntries;
        }

        public RenderedOutput renderOutput(boolean showDiag) {
            return renderOutputEntries(outputEntries, showDiag);
        }

        public String getFormattedOutput(boolean showDiag) {
            return renderOutput(showDiag).getText();
        }

        public String getFormattedOutput() {
            return renderOutput(true).getText();
        }

        public long getDurationMillis() {
            return durationMillis;
        }
    }

    /** Represents an auto-completion result for the editor. */
    public static final class CompletionResult {
        private final int anchorOffset;
        private final List<String> suggestions;

        public CompletionResult(int anchorOffset, List<String> suggestions) {
            this.anchorOffset = anchorOffset;
            this.suggestions = Collections.unmodifiableList(new ArrayList<>(suggestions));
        }

        public int getAnchorOffset() {
            return anchorOffset;
        }

        public List<String> getSuggestions() {
            return suggestions;
        }
    }

    /** Slice of the document corresponding to one JShell snippet. */
    /** Maps text offsets to 1-based line numbers, with the same line delimiters as StyledText. */
    private static final class LineIndex {
        private final int[] lineStarts;

        LineIndex(String text) {
            List<Integer> starts = new ArrayList<>();
            starts.add(0);
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '\n' || (c == '\r' && (i + 1 >= text.length() || text.charAt(i + 1) != '\n'))) {
                    starts.add(i + 1);
                }
            }
            lineStarts = starts.stream().mapToInt(Integer::intValue).toArray();
        }

        /** Returns the 1-based line number containing {@code offset}. */
        int lineOf(int offset) {
            int idx = java.util.Arrays.binarySearch(lineStarts, offset);
            return (idx >= 0 ? idx : -idx - 2) + 1;
        }
    }

    public static final class SnippetSlice {
        private final String source;
        private final int startOffset;
        private final int endOffset;
        private final Completeness completeness;

        public SnippetSlice(
                String source, int startOffset, int endOffset, Completeness completeness) {
            this.source = source;
            this.startOffset = startOffset;
            this.endOffset = endOffset;
            this.completeness = completeness;
        }

        public String getSource() {
            return source;
        }

        public int getStartOffset() {
            return startOffset;
        }

        public int getEndOffset() {
            return endOffset;
        }

        public Completeness getCompleteness() {
            return completeness;
        }
    }

    private final List<String> dialogClasspathEntries = new ArrayList<>();
    private final List<String> effectiveClasspathEntries = new ArrayList<>();
    private final MavenDependencyResolver mavenResolver;
    private List<String> cachedDepsCoordinates = null;
    private final Map<String, List<String>> cachedDepsJars = new LinkedHashMap<>();
    private final Map<String, String> cachedDepsErrors = new LinkedHashMap<>();
    private int depsResolutionCount = 0;
    private JShell completionShell;

    public JShellEngine() {
        this(new MavenDependencyResolver());
    }

    public JShellEngine(MavenDependencyResolver mavenResolver) {
        this.mavenResolver = mavenResolver != null ? mavenResolver : new MavenDependencyResolver();
        this.completionShell = createLocalJShell(new ByteArrayOutputStream(), new ByteArrayOutputStream());
    }

    /**
     * Returns an unmodifiable view of the effective classpath entries
     * (entries from the Classpath &amp; Maven dialog PLUS resolved {@code //DEPS} entries).
     */
    public synchronized List<String> getClasspathEntries() {
        return Collections.unmodifiableList(new ArrayList<>(effectiveClasspathEntries));
    }

    /**
     * Returns an unmodifiable view of the classpath entries configured via the
     * Classpath &amp; Maven dependencies dialog (excluding {@code //DEPS} entries).
     */
    public synchronized List<String> getDialogClasspathEntries() {
        return Collections.unmodifiableList(new ArrayList<>(dialogClasspathEntries));
    }

    /** Returns the number of times individual {@code //DEPS} coordinates were resolved. */
    public synchronized int getDepsResolutionCount() {
        return depsResolutionCount;
    }

    /** Replaces the dialog-configured classpath entries and updates the effective classpath. */
    public synchronized void setClasspathEntries(List<String> entries) {
        dialogClasspathEntries.clear();
        if (entries != null) {
            for (String entry : entries) {
                if (entry != null && !entry.isBlank() && !dialogClasspathEntries.contains(entry.trim())) {
                    dialogClasspathEntries.add(entry.trim());
                }
            }
        }
        rebuildEffectiveClasspath();
    }

    /** Adds a single dialog-configured classpath entry if not already present. */
    public synchronized void addClasspathEntry(String path) {
        if (path != null && !path.isBlank()) {
            String trimmed = path.trim();
            if (!dialogClasspathEntries.contains(trimmed)) {
                dialogClasspathEntries.add(trimmed);
                rebuildEffectiveClasspath();
            }
        }
    }

    /**
     * Inspects {@code sourceText} for {@code //DEPS} lines on edit events.
     * <ul>
     *   <li>If no {@code //DEPS} entry changed since the previous check, does nothing.</li>
     *   <li>If any {@code //DEPS} entry changed, downloads only the changed entries,
     *       ensures all other {@code //DEPS} entries are downloaded, and updates the
     *       effective classpath to match the dialog entries plus current {@code //DEPS} entries.</li>
     * </ul>
     *
     * @return {@code true} if the {@code //DEPS} entries changed, {@code false} if unchanged
     */
    public synchronized boolean updateDepsFromSource(String sourceText) {
        String safeText = sourceText != null ? sourceText : "";
        List<DepsDirective> directives = MavenDependencyResolver.extractDepsDirectives(safeText);
        List<String> currentCoords = new ArrayList<>(directives.size());
        for (DepsDirective directive : directives) {
            currentCoords.add(directive.getCoordinate());
        }

        // If the editing did not change any //DEPS entry, don't do anything
        if (cachedDepsCoordinates != null && cachedDepsCoordinates.equals(currentCoords)) {
            return false;
        }

        Set<String> currentCoordSet = new LinkedHashSet<>(currentCoords);
        cachedDepsJars.keySet().retainAll(currentCoordSet);
        cachedDepsErrors.keySet().retainAll(currentCoordSet);

        for (String coord : currentCoordSet) {
            if (!MavenDependencyResolver.isValidCoordinate(coord)) {
                cachedDepsJars.remove(coord);
                cachedDepsErrors.put(coord, "Invalid //DEPS Maven coordinate: " + coord);
                continue;
            }

            List<String> existingJars = cachedDepsJars.get(coord);
            if (existingJars != null
                    && areAllFilesPresent(existingJars)
                    && mavenResolver.isCoordinateDownloaded(coord)) {
                // Already downloaded and verified on disk
                cachedDepsErrors.remove(coord);
                continue;
            }

            // Download only the changed (or missing) entry
            try {
                depsResolutionCount++;
                List<String> resolvedJars = mavenResolver.resolveCoordinate(coord);
                cachedDepsJars.put(coord, Collections.unmodifiableList(new ArrayList<>(resolvedJars)));
                cachedDepsErrors.remove(coord);
            } catch (Exception ex) {
                cachedDepsJars.remove(coord);
                cachedDepsErrors.put(
                        coord, "Failed to resolve //DEPS " + coord + ": " + ex.getMessage());
            }
        }

        cachedDepsCoordinates = new ArrayList<>(currentCoords);
        rebuildEffectiveClasspath();
        return true;
    }

    private void rebuildEffectiveClasspath() {
        Set<String> combined = new LinkedHashSet<>(dialogClasspathEntries);
        if (cachedDepsCoordinates != null) {
            for (String coord : cachedDepsCoordinates) {
                List<String> jars = cachedDepsJars.get(coord);
                if (jars != null) {
                    combined.addAll(jars);
                }
            }
        }
        effectiveClasspathEntries.clear();
        effectiveClasspathEntries.addAll(combined);
    }

    private static boolean areAllFilesPresent(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return false;
        }
        for (String path : paths) {
            if (!new File(path).isFile()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Splits a multi-snippet source text into individual {@link SnippetSlice} items
     * with exact character offsets in {@code fullText}.
     */
    public List<SnippetSlice> splitSnippets(String fullText) {
        if (fullText == null || fullText.isEmpty()) {
            return Collections.emptyList();
        }
        synchronized (this) {
            ensureCompletionShell();
            return splitSnippetsWithAnalysis(completionShell.sourceCodeAnalysis(), fullText);
        }
    }

    private List<SnippetSlice> splitSnippetsWithAnalysis(
            SourceCodeAnalysis analysis, String fullText) {
        List<SnippetSlice> slices = new ArrayList<>();
        int currentOffset = 0;
        int totalLength = fullText.length();

        while (currentOffset < totalLength) {
            String remaining = fullText.substring(currentOffset);
            if (remaining.isBlank()) {
                break;
            }
            CompletionInfo info = analysis.analyzeCompletion(remaining);
            String remainingAfter = info.remaining();
            int consumedLength = remaining.length() - (remainingAfter != null ? remainingAfter.length() : 0);
            if (consumedLength <= 0) {
                consumedLength = remaining.length();
            }

            String rawSlice = remaining.substring(0, consumedLength);
            int leadingTrim = countLeadingWhitespace(rawSlice);
            int trailingTrim = countTrailingWhitespace(rawSlice);

            int sliceStart = currentOffset + leadingTrim;
            int sliceEnd = currentOffset + consumedLength - trailingTrim;
            if (sliceEnd > sliceStart && info.completeness() != Completeness.EMPTY) {
                String evalSource = info.source();
                if (evalSource == null || evalSource.isBlank()) {
                    evalSource = fullText.substring(sliceStart, sliceEnd);
                } else {
                    // analyzeCompletion includes the blank lines before the snippet. Drop them, so the
                    // evaluated source starts at sliceStart: diagnostic positions are relative to it,
                    // and JShell reports wrong stack trace line numbers when the source starts with
                    // blank lines (always line 1).
                    evalSource = evalSource.substring(countLeadingWhitespace(evalSource));
                }
                slices.add(new SnippetSlice(evalSource, sliceStart, sliceEnd, info.completeness()));
            }
            currentOffset += consumedLength;
        }
        return slices;
    }

    /**
     * Evaluates the entire {@code fullText} from a clean JShell state (scratchpad style).
     * Updates the internal warm JShell instance so subsequent code completions have access
     * to all declarations, imports, and classpaths from this run.
     */
    public EvaluationResult evaluateScratchpad(String fullText) {
        return evaluateScratchpad(fullText, "");
    }

    /**
     * Same as {@link #evaluateScratchpad(String)}, with {@code stdinText} as the standard input.
     *
     * <p>The snippets read it like typed input: one line per read, and end of input (instead of
     * blocking) once it is used up. Every evaluation reads it again from the start. The lines
     * read are echoed in the standard output of the snippet that read them
     * (see {@link SnippetResult#getStdoutParts()}).
     */
    public synchronized EvaluationResult evaluateScratchpad(String fullText, String stdinText) {
        long startNanos = System.nanoTime();
        String sourceText = fullText != null ? fullText : "";

        updateDepsFromSource(sourceText);

        StdoutCapture outBytes = new StdoutCapture();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        JShell shell = createLocalJShell(outBytes, errBytes);
        for (String cp : effectiveClasspathEntries) {
            shell.addToClasspath(cp);
        }

        List<SnippetResult> snippetResults = new ArrayList<>();
        List<DiagnosticItem> allDiagnostics = new ArrayList<>();
        List<OutputEntry> outputEntries = new ArrayList<>();

        if (!cachedDepsErrors.isEmpty()) {
            List<DepsDirective> depsDirectives =
                    MavenDependencyResolver.extractDepsDirectives(sourceText);
            for (DepsDirective directive : depsDirectives) {
                String coord = directive.getCoordinate();
                String errMsg = cachedDepsErrors.get(coord);
                if (errMsg != null) {
                    allDiagnostics.add(new DiagnosticItem(
                            directive.getStartOffset(),
                            directive.getEndOffset(),
                            directive.getStartOffset(),
                            errMsg,
                            true));
                    outputEntries.add(new OutputEntry(
                            "//DEPS",
                            coord,
                            "",
                            "",
                            null,
                            List.of(new ProblemItem(ProblemKind.ERROR, errMsg))));
                }
            }
        }

        SourceCodeAnalysis analysis = shell.sourceCodeAnalysis();
        List<SnippetSlice> slices = splitSnippetsWithAnalysis(analysis, sourceText);

        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        InputStream originalIn = System.in;
        PrintStream captureOut = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream captureErr = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        // One stream for the whole evaluation: a snippet continues where the previous one stopped
        InputStream stdin = new TerminalInputStream(toStdinBytes(stdinText), outBytes);

        try {
            System.setOut(captureOut);
            System.setErr(captureErr);
            System.setIn(stdin);

            LineIndex lineIndex = new LineIndex(sourceText);
            // JShell snippet id -> editor line where the snippet starts, to map stack traces
            Map<String, Integer> snippetStartLines = new HashMap<>();
            for (SnippetSlice slice : slices) {
                int sliceStartLine = lineIndex.lineOf(slice.getStartOffset());
                outBytes.reset();
                errBytes.reset();

                List<DiagnosticItem> sliceDiags = new ArrayList<>();
                Snippet.Status status = Snippet.Status.VALID;
                String value = null;
                String exceptionText = null;

                if (slice.getCompleteness() == Completeness.DEFINITELY_INCOMPLETE
                        || slice.getCompleteness() == Completeness.CONSIDERED_INCOMPLETE) {
                    // Evaluate anyway so JShell emits accurate syntax diagnostics
                    List<SnippetEvent> events = shell.eval(slice.getSource());
                    for (SnippetEvent event : events) {
                        status = event.status();
                        if (event.snippet() != null) {
                            snippetStartLines.put(event.snippet().id(), sliceStartLine);
                        }
                        collectDiagnostics(shell, event.snippet(), sourceText, slice, sliceDiags);
                    }
                    if (sliceDiags.isEmpty()) {
                        sliceDiags.add(new DiagnosticItem(
                                slice.getStartOffset(),
                                slice.getEndOffset(),
                                slice.getEndOffset(),
                                "Incomplete statement or expression",
                                true));
                    }
                } else {
                    List<SnippetEvent> events = shell.eval(slice.getSource());
                    for (SnippetEvent event : events) {
                        if (event.causeSnippet() != null) {
                            continue;
                        }
                        if (event.snippet() != null) {
                            snippetStartLines.put(event.snippet().id(), sliceStartLine);
                        }
                        status = event.status();
                        value = event.value();
                        collectDiagnostics(shell, event.snippet(), sourceText, slice, sliceDiags);

                        if (status == Snippet.Status.RECOVERABLE_DEFINED
                                || status == Snippet.Status.RECOVERABLE_NOT_DEFINED) {
                            List<String> unresolved =
                                    shell.unresolvedDependencies(( jdk.jshell.DeclarationSnippet ) event.snippet())
                                            .toList();
                            if (!unresolved.isEmpty()) {
                                String msg = "Unresolved reference(s): " + String.join(", ", unresolved);
                                sliceDiags.add(new DiagnosticItem(
                                        slice.getStartOffset(),
                                        slice.getEndOffset(),
                                        slice.getStartOffset(),
                                        msg,
                                        true));
                            }
                        }

                        JShellException ex = event.exception();
                        if (ex != null) {
                            exceptionText = formatJShellException(ex, snippetStartLines);
                        }
                    }
                }

                captureOut.flush();
                captureErr.flush();
                List<OutputPart> stdoutParts = outBytes.parts();
                String stderr = errBytes.toString(StandardCharsets.UTF_8);

                allDiagnostics.addAll(sliceDiags);
                SnippetResult snippetResult = new SnippetResult(
                        slice.getSource(),
                        slice.getStartOffset(),
                        slice.getEndOffset(),
                        status,
                        value,
                        stdoutParts,
                        stderr,
                        exceptionText,
                        sliceDiags);
                snippetResults.add(snippetResult);
                int headerLine = lineIndex.lineOf(findHeaderLineOffset(sourceText, slice));
                outputEntries.add(buildSnippetOutputEntry(headerLine, snippetResult));
            }
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            System.setIn(originalIn);
            captureOut.close();
            captureErr.close();
        }

        // Replace warm completion shell with this newly evaluated shell
        if (this.completionShell != null) {
            try {
                this.completionShell.close();
            } catch (Exception ignored) {
                // ignore close failure
            }
        }
        this.completionShell = shell;

        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        return new EvaluationResult(snippetResults, allDiagnostics, outputEntries, elapsedMillis);
    }

    /**
     * Computes auto-completion suggestions at {@code cursorOffset} within {@code fullText}.
     */
    public synchronized CompletionResult getCompletions(String fullText, int cursorOffset) {
        if (fullText == null) {
            return new CompletionResult(0, Collections.emptyList());
        }
        int safeCursor = Math.max(0, Math.min(cursorOffset, fullText.length()));
        ensureCompletionShell();
        SourceCodeAnalysis analysis = completionShell.sourceCodeAnalysis();

        // Find the snippet containing the cursor so completion anchor is accurate
        int snippetStart = findCurrentSnippetStart(analysis, fullText, safeCursor);
        String snippetPrefix = fullText.substring(snippetStart);
        int relativeCursor = safeCursor - snippetStart;

        int tokenStart = relativeCursor;
        while (tokenStart > 0
                && Character.isJavaIdentifierPart(snippetPrefix.charAt(tokenStart - 1))) {
            tokenStart--;
        }
        String typedFilter = snippetPrefix.substring(tokenStart, relativeCursor);
        String filterLower = typedFilter.toLowerCase(Locale.ROOT);

        List<Suggestion> candidates = new ArrayList<>();
        int[] anchor = new int[] {-1};

        if (tokenStart < relativeCursor) {
            String prefixAtTokenStart =
                    snippetPrefix.substring(0, tokenStart) + snippetPrefix.substring(relativeCursor);
            int[] baseAnchor = new int[] {-1};
            List<Suggestion> baseSuggestions =
                    analysis.completionSuggestions(prefixAtTokenStart, tokenStart, baseAnchor);
            if (!baseSuggestions.isEmpty()) {
                candidates.addAll(baseSuggestions);
                anchor[0] = tokenStart;
            }
            int[] directAnchor = new int[] {-1};
            List<Suggestion> directSuggestions =
                    analysis.completionSuggestions(snippetPrefix, relativeCursor, directAnchor);
            if (directAnchor[0] == tokenStart || candidates.isEmpty()) {
                candidates.addAll(directSuggestions);
                if (anchor[0] < 0) {
                    anchor[0] = directAnchor[0];
                }
            }
        } else {
            candidates.addAll(
                    analysis.completionSuggestions(snippetPrefix, relativeCursor, anchor));
        }

        List<Suggestion> filtered = new ArrayList<>();
        for (Suggestion s : candidates) {
            String cont = s.continuation();
            if (cont == null || cont.isEmpty()) {
                continue;
            }
            if (filterLower.isEmpty() || cont.toLowerCase(Locale.ROOT).contains(filterLower)) {
                filtered.add(s);
            }
        }

        filtered.sort(
                Comparator.comparing((Suggestion s) ->
                                !filterLower.isEmpty() && s.continuation().startsWith(typedFilter))
                        .reversed()
                        .thenComparing(
                                (Suggestion s) ->
                                        !filterLower.isEmpty()
                                                && s.continuation()
                                                        .toLowerCase(Locale.ROOT)
                                                        .startsWith(filterLower),
                                Comparator.reverseOrder())
                        .thenComparing(Suggestion::matchesType, Comparator.reverseOrder())
                        .thenComparing(Suggestion::continuation, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(Suggestion::continuation));

        Set<String> uniqueMatches = new LinkedHashSet<>();
        for (Suggestion s : filtered) {
            uniqueMatches.add(s.continuation());
        }

        int resolvedRelAnchor = (tokenStart < relativeCursor)
                ? tokenStart
                : (anchor[0] >= 0 ? anchor[0] : relativeCursor);
        int absoluteAnchor = snippetStart + resolvedRelAnchor;
        return new CompletionResult(absoluteAnchor, new ArrayList<>(uniqueMatches));
    }

    private int findCurrentSnippetStart(
            SourceCodeAnalysis analysis, String fullText, int cursorOffset) {
        int currentOffset = 0;
        while (currentOffset < cursorOffset) {
            String remaining = fullText.substring(currentOffset);
            if (remaining.isBlank()) {
                break;
            }
            CompletionInfo info = analysis.analyzeCompletion(remaining);
            String remainingAfter = info.remaining();
            int consumed = remaining.length() - (remainingAfter != null ? remainingAfter.length() : 0);
            if (consumed <= 0 || currentOffset + consumed >= cursorOffset) {
                int leading = countLeadingWhitespace(remaining);
                return Math.min(cursorOffset, currentOffset + leading);
            }
            currentOffset += consumed;
        }
        return currentOffset;
    }

    private void collectDiagnostics(
            JShell shell,
            Snippet snippet,
            String fullText,
            SnippetSlice slice,
            List<DiagnosticItem> target) {
        if (snippet == null) {
            return;
        }
        String rawSliceText = fullText.substring(slice.getStartOffset(), slice.getEndOffset());
        String evalSource = slice.getSource();
        // If analyzeCompletion appended a synthetic ';', clamp diagnostic offsets to rawSliceText length
        int maxRelativeOffset = rawSliceText.length();

        List<Diag> diags = shell.diagnostics(snippet).toList();
        for (Diag diag : diags) {
            int relStart = (int) Math.max(0, Math.min(diag.getStartPosition(), maxRelativeOffset));
            int relEnd = (int) Math.max(relStart, Math.min(diag.getEndPosition(), maxRelativeOffset));
            int relPos = (int) Math.max(0, Math.min(diag.getPosition(), maxRelativeOffset));

            int docStart = slice.getStartOffset() + relStart;
            int docEnd = slice.getStartOffset() + relEnd;
            int docPos = slice.getStartOffset() + relPos;

            // Ensure squiggle spans at least 1 character when possible so it is visible in the editor
            if (docEnd <= docStart && fullText.length() > 0) {
                if (docStart < slice.getEndOffset()) {
                    docEnd = docStart + 1;
                } else if (docStart > slice.getStartOffset()) {
                    docStart = docStart - 1;
                    docEnd = docStart + 1;
                }
            }

            String message = diag.getMessage(Locale.ENGLISH);
            if (evalSource != null && message != null) {
                message = message.trim();
            }
            target.add(new DiagnosticItem(docStart, docEnd, docPos, message, diag.isError()));
        }
    }

    /**
     * Returns the offset of the line shown in a snippet's output header:
     * the first line that is not blank and not a {@code //} comment
     * (same rule as {@link #buildSnippetOutputEntry}).
     */
    private static int findHeaderLineOffset(String sourceText, SnippetSlice slice) {
        int end = slice.getEndOffset();
        int pos = slice.getStartOffset();
        while (pos < end) {
            int eol = sourceText.indexOf('\n', pos);
            if (eol < 0 || eol > end) {
                eol = end;
            }
            String line = sourceText.substring(pos, eol).strip();
            if (!line.isEmpty() && !line.startsWith("//")) {
                return pos;
            }
            pos = eol + 1;
        }
        return slice.getStartOffset();
    }

    /**
     * Formats a stack frame. Frames in snippets ({@code #<snippet id>:<line in snippet>})
     * are shown with the editor line number instead.
     */
    private static String formatStackFrame(StackTraceElement frame, Map<String, Integer> snippetStartLines) {
        String file = frame.getFileName();
        if (file != null && file.startsWith("#") && frame.getLineNumber() > 0) {
            Integer startLine = snippetStartLines.get(file.substring(1));
            if (startLine != null) {
                int line = startLine + frame.getLineNumber() - 1;
                String className = frame.getClassName();
                String where = className == null || className.isEmpty()
                        ? frame.getMethodName()
                        : className + "." + frame.getMethodName();
                return where == null || where.isEmpty() ? "line " + line : where + " (line " + line + ")";
            }
        }
        return frame.toString();
    }

    private static String formatJShellException(JShellException ex, Map<String, Integer> snippetStartLines) {
        if (ex instanceof EvalException evalEx) {
            StringBuilder sb = new StringBuilder();
            sb.append(evalEx.getExceptionClassName());
            if (evalEx.getMessage() != null) {
                sb.append(": ").append(evalEx.getMessage());
            }
            StackTraceElement[] trace = evalEx.getStackTrace();
            if (trace != null && trace.length > 0) {
                int limit = Math.min(trace.length, 5);
                for (int i = 0; i < limit; i++) {
                    sb.append("\n  at ").append(formatStackFrame(trace[i], snippetStartLines));
                }
            }
            return sb.toString();
        } else if (ex instanceof UnresolvedReferenceException unresEx) {
            return "Unresolved reference in: " + unresEx.getSnippet().source();
        }
        return ex.getClass().getSimpleName() + ": " + ex.getMessage();
    }

    /**
     * @param line the editor line number (1-based) shown in the header
     */
    private static OutputEntry buildSnippetOutputEntry(int line, SnippetResult result) {
        String compactSource = result.getSource().strip();
        List<String> nonCommentLines = compactSource.lines()
                .map(String::strip)
                .filter(l -> !l.isEmpty() && !l.startsWith("//"))
                .toList();
        String firstLine = !nonCommentLines.isEmpty()
                ? nonCommentLines.get(0)
                : compactSource.lines().findFirst().orElse("");
        if (nonCommentLines.size() > 1) {
            firstLine += " ...";
        }

        List<ProblemItem> problems = new ArrayList<>();
        for (DiagnosticItem diag : result.getDiagnostics()) {
            problems.add(new ProblemItem(ProblemKind.ERROR, diag.getMessage()));
        }
        if (result.getExceptionMessage() != null) {
            problems.add(new ProblemItem(ProblemKind.EXCEPTION, result.getExceptionMessage()));
        }

        return new OutputEntry(
                Integer.toString(line),
                firstLine,
                result.getStdoutParts(),
                result.getStderr(),
                result.getValue(),
                problems);
    }

    private static RenderedOutput renderOutputEntries(
            List<OutputEntry> entries, boolean showDiag) {
        StringBuilder sb = new StringBuilder();
        List<OutputSpan> spans = new ArrayList<>();

        for (OutputEntry entry : entries) {
            if (showDiag) {
                appendSpan(sb, spans, entry.getHeaderText(), OutputStyleKind.HEADER);
                sb.append('\n');

                if (!entry.getStdout().isEmpty()) {
                    appendIndentedParts(sb, spans, "  out: ", entry.getStdoutParts());
                }
                if (!entry.getStderr().isEmpty()) {
                    appendSpan(
                            sb,
                            spans,
                            indentLines("  err: ", entry.getStderr()),
                            OutputStyleKind.STDERR);
                }
                if (entry.getValue() != null) {
                    appendSpan(sb, spans, "  ==> " + entry.getValue(), OutputStyleKind.VALUE);
                    sb.append('\n');
                }
                for (ProblemItem problem : entry.getProblems()) {
                    appendSpan(
                            sb,
                            spans,
                            "  [" + problem.getKind().getLabel() + "] " + problem.getMessage(),
                            OutputStyleKind.PROBLEM);
                    sb.append('\n');
                }
                sb.append('\n');
            } else {
                for (OutputPart part : entry.getStdoutParts()) {
                    appendSpan(sb, spans, part.text().replace("\r\n", "\n"), stdoutKind(part));
                }
                if (!entry.getStderr().isEmpty()) {
                    appendSpan(
                            sb,
                            spans,
                            entry.getStderr().replace("\r\n", "\n"),
                            OutputStyleKind.STDERR);
                }
                if (entry.hasProblems()) {
                    if (sb.length() > 0) {
                        if (sb.charAt(sb.length() - 1) != '\n') {
                            sb.append('\n');
                        }
                        if (sb.length() < 2 || sb.charAt(sb.length() - 2) != '\n') {
                            sb.append('\n');
                        }
                    }
                    appendSpan(sb, spans, entry.getHeaderText(), OutputStyleKind.HEADER);
                    sb.append('\n');
                    for (ProblemItem problem : entry.getProblems()) {
                        appendSpan(
                                sb,
                                spans,
                                "  [" + problem.getKind().getLabel() + "] " + problem.getMessage(),
                                OutputStyleKind.PROBLEM);
                        sb.append('\n');
                    }
                    sb.append('\n');
                }
            }
        }

        return new RenderedOutput(sb.toString(), spans);
    }

    private static void appendSpan(
            StringBuilder sb, List<OutputSpan> spans, String text, OutputStyleKind kind) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int start = sb.length();
        sb.append(text);
        spans.add(new OutputSpan(start, text.length(), kind));
    }

    private static OutputStyleKind stdoutKind(OutputPart part) {
        return part.input() ? OutputStyleKind.STDIN : OutputStyleKind.STDOUT;
    }

    /**
     * Same layout as {@link #indentLines}, for output mixed with echoed input: a line can start
     * with a prompt the program printed and end with the input it read.
     */
    private static void appendIndentedParts(
            StringBuilder sb, List<OutputSpan> spans, String prefix, List<OutputPart> parts) {
        boolean atLineStart = true;
        for (OutputPart part : parts) {
            String text = part.text().replace("\r\n", "\n");
            int pos = 0;
            while (pos < text.length()) {
                int nl = text.indexOf('\n', pos);
                int end = nl >= 0 ? nl + 1 : text.length();
                if (atLineStart) {
                    appendSpan(sb, spans, prefix, OutputStyleKind.STDOUT);
                }
                appendSpan(sb, spans, text.substring(pos, end), stdoutKind(part));
                atLineStart = nl >= 0;
                pos = end;
            }
        }
        if (!atLineStart) {
            sb.append('\n');
        }
    }

    private static String indentLines(String prefix, String text) {
        StringBuilder sb = new StringBuilder();
        String normalized = text.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        int limit = lines.length;
        if (limit > 0 && lines[limit - 1].isEmpty()) {
            limit--;
        }
        for (int i = 0; i < limit; i++) {
            sb.append(prefix).append(lines[i]).append("\n");
        }
        return sb.toString();
    }

    private void ensureCompletionShell() {
        if (completionShell == null) {
            completionShell = createLocalJShell(
                    new ByteArrayOutputStream(), new ByteArrayOutputStream());
            for (String cp : effectiveClasspathEntries) {
                completionShell.addToClasspath(cp);
            }
        }
    }

    private static JShell createLocalJShell(
            ByteArrayOutputStream outBytes, ByteArrayOutputStream errBytes) {
        PrintStream outStream = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream errStream = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        return JShell.builder()
                .out(outStream)
                .err(errStream)
                .executionEngine("local")
                .build();
    }

    /**
     * The standard input bytes: line ends normalized to '\n', and a final '\n' added when
     * missing, as if Enter had been pressed after the last line.
     */
    static byte[] toStdinBytes(String stdinText) {
        if (stdinText == null || stdinText.isEmpty()) {
            return new byte[0];
        }
        String normalized = stdinText.replace("\r\n", "\n").replace('\r', '\n');
        if (!normalized.endsWith("\n")) {
            normalized += "\n";
        }
        return normalized.getBytes(StandardCharsets.UTF_8);
    }

    private static int countLeadingWhitespace(String s) {
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int countTrailingWhitespace(String s) {
        int i = s.length();
        while (i > 0 && Character.isWhitespace(s.charAt(i - 1))) {
            i--;
        }
        return s.length() - i;
    }

    @Override
    public synchronized void close() {
        if (completionShell != null) {
            completionShell.close();
            completionShell = null;
        }
    }
}
