package com.github.mnita.jshellide.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.github.mnita.jshellide.engine.JShellEngine.CompletionResult;
import com.github.mnita.jshellide.engine.JShellEngine.DiagnosticItem;
import com.github.mnita.jshellide.engine.JShellEngine.EvaluationResult;
import com.github.mnita.jshellide.engine.JShellEngine.OutputEntry;
import com.github.mnita.jshellide.engine.JShellEngine.OutputSpan;
import com.github.mnita.jshellide.engine.JShellEngine.OutputStyleKind;
import com.github.mnita.jshellide.engine.JShellEngine.ProblemKind;
import com.github.mnita.jshellide.engine.JShellEngine.RenderedOutput;
import com.github.mnita.jshellide.engine.JShellEngine.SnippetResult;
import com.github.mnita.jshellide.engine.JShellEngine.SnippetSlice;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class JShellEngineTest {

    private JShellEngine engine;

    @Before
    public void setUp() {
        engine = new JShellEngine();
    }

    @After
    public void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    public void testSplitSnippets() {
        String code = """
                import java.util.List;
                int x = 10;
                int y = x * 2
                """;
        List<SnippetSlice> slices = engine.splitSnippets(code);
        assertEquals(3, slices.size());
        assertTrue(slices.get(0).getSource().contains("import java.util.List;"));
        assertTrue(slices.get(1).getSource().contains("int x = 10;"));
        assertTrue(slices.get(2).getSource().contains("int y = x * 2"));
    }

    @Test
    public void testEvaluateScratchpadAndCaptureOutput() {
        String code = """
                int a = 20;
                int b = 22;
                System.out.println("Sum is " + (a + b));
                a + b
                """;
        EvaluationResult result = engine.evaluateScratchpad(code);
        assertNotNull(result);
        assertTrue(result.getDiagnostics().isEmpty());
        assertEquals(4, result.getSnippetResults().size());

        SnippetResult printSnippet = result.getSnippetResults().get(2);
        assertTrue(printSnippet.getStdout().contains("Sum is 42"));

        SnippetResult exprSnippet = result.getSnippetResults().get(3);
        assertEquals("42", exprSnippet.getValue());
        assertTrue(result.getFormattedOutput().contains("==> 42"));
    }

    @Test
    public void testScratchpadUsesCleanStateBetweenEvaluations() {
        engine.evaluateScratchpad("int counter = 100;");
        // Evaluate new scratchpad code that does not define 'counter'
        EvaluationResult secondRun = engine.evaluateScratchpad("counter + 1");
        assertFalse(
                "Expected error because 'counter' should not persist across clean scratchpad runs",
                secondRun.getDiagnostics().isEmpty());
    }

    @Test
    public void testErrorDiagnosticsOffsetsForSquiggles() {
        String code = "int valid = 1;\nint broken = \"notAnInt\";\n";
        EvaluationResult result = engine.evaluateScratchpad(code);
        List<DiagnosticItem> diags = result.getDiagnostics();
        assertFalse(diags.isEmpty());

        DiagnosticItem diag = diags.get(0);
        int SecondLineStart = code.indexOf("int broken");
        assertTrue(diag.getStartOffset() >= SecondLineStart);
        assertTrue(diag.getEndOffset() > diag.getStartOffset());
        assertTrue(diag.getEndOffset() <= code.length());
        assertFalse(diag.getMessage().isBlank());
    }

    @Test
    public void testRuntimeExceptionCapture() {
        String code = "int x = 1 / 0;";
        EvaluationResult result = engine.evaluateScratchpad(code);
        assertEquals(1, result.getSnippetResults().size());
        SnippetResult sr = result.getSnippetResults().get(0);
        assertNotNull(sr.getExceptionMessage());
        assertTrue(sr.getExceptionMessage().contains("ArithmeticException"));
    }

    @Test
    public void testCompletionsIncludeEditorDeclarations() {
        String setupCode = "String customGreeting = \"hello\";\n";
        engine.evaluateScratchpad(setupCode);

        String editorWithPrefix = setupCode + "customGreet";
        CompletionResult completions =
                engine.getCompletions(editorWithPrefix, editorWithPrefix.length());
        assertTrue(
                "Expected completion suggestions to include 'customGreeting'",
                completions.getSuggestions().stream().anyMatch(s -> s.contains("customGreeting")));
    }

    @Test
    public void testCompletionsSupportCaseInsensitiveSubstringMatch() {
        String setup = "import java.text.DateFormat;\n";
        engine.evaluateScratchpad(setup);

        String codeWithTime = setup + "DateFormat.time";
        CompletionResult timeResult =
                engine.getCompletions(codeWithTime, codeWithTime.length());
        assertEquals(codeWithTime.indexOf("time"), timeResult.getAnchorOffset());
        assertTrue(
                "Expected 'getTimeInstance' when typing 'DateFormat.time'",
                timeResult.getSuggestions().stream().anyMatch(s -> s.startsWith("getTimeInstance")));
        assertTrue(
                "Expected 'getDateTimeInstance' when typing 'DateFormat.time'",
                timeResult.getSuggestions().stream().anyMatch(s -> s.startsWith("getDateTimeInstance")));

        String codeWithInst = setup + "DateFormat.inst";
        CompletionResult instResult =
                engine.getCompletions(codeWithInst, codeWithInst.length());
        assertEquals(codeWithInst.indexOf("inst"), instResult.getAnchorOffset());
        assertTrue(
                "Expected 'getDateInstance' when typing 'DateFormat.inst'",
                instResult.getSuggestions().stream().anyMatch(s -> s.startsWith("getDateInstance")));
        assertTrue(
                "Expected 'getInstance' when typing 'DateFormat.inst'",
                instResult.getSuggestions().stream().anyMatch(s -> s.startsWith("getInstance")));
    }

    @Test
    public void testDepsDirectiveResolvesAndDoesNotMutateDialogClasspath() {
        String codeWithDeps = """
                //DEPS junit:junit:4.13.2
                import org.junit.Assert;
                Assert.assertEquals(10, 5 + 5);
                "deps-ok"
                """;
        EvaluationResult result = engine.evaluateScratchpad(codeWithDeps);
        assertTrue("Expected no diagnostics when //DEPS resolves cleanly", result.getDiagnostics().isEmpty());
        assertEquals(3, result.getSnippetResults().size());
        assertEquals("\"deps-ok\"", result.getSnippetResults().get(2).getValue());
        assertFalse(
                "Effective classpath should include resolved //DEPS JARs",
                engine.getClasspathEntries().isEmpty());
        assertTrue(
                "//DEPS must not be added to dialog classpath entries",
                engine.getDialogClasspathEntries().isEmpty());
    }

    @Test
    public void testIncrementalDepsCachingAndClasspathUpdatesOnEdit() {
        engine.setClasspathEntries(List.of("/dialog/configured.jar"));
        assertEquals(0, engine.getDepsResolutionCount());

        String firstEdit = """
                //DEPS org.hamcrest:hamcrest-core:1.3
                int a = 1;
                """;
        assertTrue(engine.updateDepsFromSource(firstEdit));
        assertEquals(1, engine.getDepsResolutionCount());
        assertTrue(engine.getClasspathEntries().contains("/dialog/configured.jar"));
        assertTrue(engine.getClasspathEntries().stream().anyMatch(p -> p.contains("hamcrest-core-1.3.jar")));

        // Editing non-DEPS code should not trigger any //DEPS work
        String secondEditSameDeps = """
                //DEPS org.hamcrest:hamcrest-core:1.3
                int a = 2;
                int b = 3;
                """;
        assertFalse(engine.updateDepsFromSource(secondEditSameDeps));
        assertEquals(1, engine.getDepsResolutionCount());

        // Adding a second //DEPS coordinate should resolve ONLY the new coordinate
        String thirdEditAddedDep = """
                //DEPS org.hamcrest:hamcrest-core:1.3
                //DEPS junit:junit:4.13.2
                int a = 2;
                """;
        assertTrue(engine.updateDepsFromSource(thirdEditAddedDep));
        assertEquals(2, engine.getDepsResolutionCount());
        assertTrue(engine.getClasspathEntries().contains("/dialog/configured.jar"));
        assertTrue(engine.getClasspathEntries().stream().anyMatch(p -> p.contains("hamcrest-core-1.3.jar")));
        assertTrue(engine.getClasspathEntries().stream().anyMatch(p -> p.contains("junit-4.13.2.jar")));

        // Removing junit from //DEPS should remove junit JAR from effective classpath without re-resolving hamcrest
        String fourthEditRemovedDep = """
                //DEPS org.hamcrest:hamcrest-core:1.3
                int a = 2;
                """;
        assertTrue(engine.updateDepsFromSource(fourthEditRemovedDep));
        assertEquals(2, engine.getDepsResolutionCount());
        assertTrue(engine.getClasspathEntries().contains("/dialog/configured.jar"));
        assertTrue(engine.getClasspathEntries().stream().anyMatch(p -> p.contains("hamcrest-core-1.3.jar")));
        assertFalse(engine.getClasspathEntries().stream().anyMatch(p -> p.contains("junit-4.13.2.jar")));
        assertEquals(List.of("/dialog/configured.jar"), engine.getDialogClasspathEntries());
    }

    @Test
    public void testInvalidDepsDirectiveEmitsDiagnosticAtTokenOffset() {
        String code = "//DEPS not-a-valid-coord\nint x = 1;\n";
        EvaluationResult result = engine.evaluateScratchpad(code);
        List<DiagnosticItem> diags = result.getDiagnostics();
        assertEquals(1, diags.size());
        DiagnosticItem diag = diags.get(0);
        assertEquals(
                "not-a-valid-coord",
                code.substring(diag.getStartOffset(), diag.getEndOffset()));
        assertTrue(diag.getMessage().contains("not-a-valid-coord"));
    }

    @Test
    public void testStructuredOutputEntriesAndShowDiagCheckedVsUnchecked() {
        String code = """
                int a = 20;
                System.out.print("Hello ");
                System.out.println("world!");
                System.err.println("something on stderr");
                a * 2
                """;
        EvaluationResult result = engine.evaluateScratchpad(code);
        List<OutputEntry> entries = result.getOutputEntries();
        assertEquals(5, entries.size());

        assertEquals("[1] int a = 20;", entries.get(0).getHeaderText());
        assertEquals("20", entries.get(0).getValue());
        assertFalse(entries.get(0).hasProblems());

        assertEquals("Hello ", entries.get(1).getStdout());
        assertEquals("world!\n", entries.get(2).getStdout().replace("\r\n", "\n"));
        assertEquals(
                "something on stderr\n",
                entries.get(3).getStderr().replace("\r\n", "\n"));
        assertEquals("40", entries.get(4).getValue());

        // Checked ("Show diag" = true): full diagnostic output
        RenderedOutput diagOut = result.renderOutput(true);
        assertEquals(result.getFormattedOutput(), diagOut.getText());
        String expectedDiagText =
                "[1] int a = 20;\n"
                        + "  ==> 20\n\n"
                        + "[2] System.out.print(\"Hello \");\n"
                        + "  out: Hello \n"
                        + "  ==> \n\n"
                        + "[3] System.out.println(\"world!\");\n"
                        + "  out: world!\n"
                        + "  ==> \n\n"
                        + "[4] System.err.println(\"something on stderr\");\n"
                        + "  err: something on stderr\n"
                        + "  ==> \n\n"
                        + "[5] a * 2\n"
                        + "  ==> 40\n\n";
        assertEquals(expectedDiagText, diagOut.getText());
        assertSpansValid(diagOut);

        // Unchecked ("Show diag" = false): clean console output without prefixes, headers, values, or blank lines
        RenderedOutput cleanOut = result.renderOutput(false);
        String expectedCleanText = "Hello world!\nsomething on stderr\n";
        assertEquals(expectedCleanText, cleanOut.getText());
        assertSpansValid(cleanOut);

        List<OutputSpan> stderrSpans = cleanOut.getSpans().stream()
                .filter(s -> s.getKind() == OutputStyleKind.STDERR)
                .toList();
        assertEquals(1, stderrSpans.size());
        OutputSpan errSpan = stderrSpans.get(0);
        assertEquals(
                "something on stderr\n",
                cleanOut.getText().substring(errSpan.getStart(), errSpan.getStart() + errSpan.getLength()));
    }

    @Test
    public void testShowDiagUncheckedIncludesSourceHeaderForErrorsExceptionsAndDepsProblems() {
        String code = """
                //DEPS bad-coord
                System.out.println("Before problem");
                int broken = "notAnInt";
                int boom = 1 / 0;
                """;
        EvaluationResult result = engine.evaluateScratchpad(code);
        List<OutputEntry> entries = result.getOutputEntries();
        assertEquals(4, entries.size());

        // [//DEPS] problem
        assertEquals("[//DEPS] bad-coord", entries.get(0).getHeaderText());
        assertTrue(entries.get(0).hasProblems());
        assertEquals(ProblemKind.ERROR, entries.get(0).getProblems().get(0).getKind());

        // Headers show the editor line number: compiler error on line 3
        assertEquals("[3] int broken = \"notAnInt\";", entries.get(2).getHeaderText());
        assertTrue(entries.get(2).hasProblems());
        assertEquals(ProblemKind.ERROR, entries.get(2).getProblems().get(0).getKind());

        // runtime exception on line 4
        assertEquals("[4] int boom = 1 / 0;", entries.get(3).getHeaderText());
        assertTrue(entries.get(3).hasProblems());
        assertEquals(ProblemKind.EXCEPTION, entries.get(3).getProblems().get(0).getKind());

        RenderedOutput cleanOut = result.renderOutput(false);
        String text = cleanOut.getText();
        assertSpansValid(cleanOut);

        // Stdout has no source header and no "out:" prefix
        assertFalse(text.contains("[2] System.out.println"));
        assertFalse(text.contains("out:"));
        assertTrue(text.contains("Before problem\n"));

        // Problems DO include source headers and [ERROR] / [EXCEPTION] markers
        assertTrue(text.contains("[//DEPS] bad-coord\n  [ERROR] "));
        assertTrue(text.contains("[3] int broken = \"notAnInt\";\n  [ERROR] "));
        assertTrue(text.contains("[4] int boom = 1 / 0;\n  [EXCEPTION] java.lang.ArithmeticException"));

        assertTrue(cleanOut.getSpans().stream().anyMatch(s -> s.getKind() == OutputStyleKind.HEADER));
        assertTrue(cleanOut.getSpans().stream().anyMatch(s -> s.getKind() == OutputStyleKind.PROBLEM));
    }

    @Test
    public void testHeadersAndStackTracesUseEditorLineNumbers() {
        String code = """
                // a comment

                int ok = 1;

                void boom(int x) {
                    int y = x + 1;
                    throw new IllegalStateException("bad " + y);
                }

                // call it
                boom(ok);
                int broken = "notAnInt";
                """;
        EvaluationResult result = engine.evaluateScratchpad(code);
        List<OutputEntry> entries = result.getOutputEntries();
        assertEquals(4, entries.size());
        assertEquals("[3] int ok = 1;", entries.get(0).getHeaderText());
        assertEquals("[5] void boom(int x) { ...", entries.get(1).getHeaderText());
        assertEquals("[11] boom(ok);", entries.get(2).getHeaderText());
        assertEquals("[12] int broken = \"notAnInt\";", entries.get(3).getHeaderText());

        String exception = entries.get(2).getProblems().get(0).getMessage();
        assertTrue(exception, exception.startsWith("java.lang.IllegalStateException: bad 2"));
        // The throw is on editor line 7, the call on line 11
        assertTrue(exception, exception.contains("\n  at boom (line 7)"));
        assertTrue(exception, exception.contains("\n  at line 11"));
        assertFalse(exception, exception.contains("#"));
    }

    @Test
    public void testShowDiagUncheckedReturnsEmptyWhenOnlyValuesProduced() {
        EvaluationResult result = engine.evaluateScratchpad("int x = 10;\nx + 5\n");
        assertFalse(result.getFormattedOutput(true).isEmpty());
        assertEquals("", result.getFormattedOutput(false));
        assertTrue(result.renderOutput(false).getSpans().isEmpty());
    }

    private static final String READ_TWO_LINES = """
            var in = new java.util.Scanner(System.in);
            System.out.print("Name? ");
            String name = in.nextLine();
            System.out.print("Age? ");
            int age = in.nextInt();
            System.out.println(name + " is " + age);
            """;

    @Test(timeout = 20_000)
    public void testStdinIsReadLineByLineAndEchoedWhereItIsRead() {
        EvaluationResult result = engine.evaluateScratchpad(READ_TWO_LINES, "Mihai\r\n42");

        assertEquals("Name? Mihai\nAge? 42\nMihai is 42\n", result.getFormattedOutput(false));

        RenderedOutput clean = result.renderOutput(false);
        assertSpansValid(clean);
        assertEquals(List.of("Mihai\n", "42\n"), textsOfKind(clean, OutputStyleKind.STDIN));
        assertEquals(
                List.of("Name? ", "Age? ", "Mihai is 42\n"),
                textsOfKind(clean, OutputStyleKind.STDOUT));

        // The echo belongs to the snippet that read the line
        SnippetResult readName = result.getSnippetResults().get(2);
        assertEquals("Mihai\n", readName.getStdout());
        assertTrue(readName.getStdoutParts().get(0).input());

        RenderedOutput diag = result.renderOutput(true);
        assertSpansValid(diag);
        assertTrue(diag.getText(), diag.getText().contains("  out: Name? \n"));
        assertTrue(diag.getText(), diag.getText().contains("  out: Mihai\n"));
        assertEquals(List.of("Mihai\n", "42\n"), textsOfKind(diag, OutputStyleKind.STDIN));
    }

    @Test(timeout = 20_000)
    public void testStdinIsReplayedFromTheStartOnEveryEvaluation() {
        String code = """
                var r = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
                System.out.println("[" + r.readLine() + "]");
                """;
        String first = engine.evaluateScratchpad(code, "one\ntwo\n").getFormattedOutput(false);
        String second = engine.evaluateScratchpad(code, "one\ntwo\n").getFormattedOutput(false);
        assertEquals("one\n[one]\n", first);
        assertEquals(first, second);
    }

    @Test(timeout = 20_000)
    public void testReadingPastTheInputEndsInsteadOfBlocking() {
        String code = """
                var r = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
                String a = r.readLine();
                String b = r.readLine();
                System.out.println(a + "," + b);
                new java.util.Scanner(System.in).nextLine();
                """;
        EvaluationResult result = engine.evaluateScratchpad(code, "only");
        String text = result.getFormattedOutput(false);
        assertTrue(text, text.contains("only\nonly,null\n"));
        assertTrue(text, text.contains("NoSuchElementException"));

        // No input at all
        EvaluationResult empty = engine.evaluateScratchpad("System.in.read()", "");
        assertEquals("-1", empty.getSnippetResults().get(0).getValue());
    }

    @Test(timeout = 20_000)
    public void testSystemInIsRestoredAfterEvaluation() {
        java.io.InputStream before = System.in;
        engine.evaluateScratchpad("System.in.read()", "x");
        assertTrue(before == System.in);
    }

    @Test
    public void testTerminalInputStreamDeliversOneLinePerRead() throws Exception {
        StringBuilder echo = new StringBuilder();
        byte[] data = "ab\ncd\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        TerminalInputStream in = new TerminalInputStream(
                data, (b, off, len) -> echo.append(new String(b, off, len, java.nio.charset.StandardCharsets.UTF_8)));
        byte[] buf = new byte[100];

        assertEquals(0, in.available());
        assertEquals(3, in.read(buf, 0, buf.length));
        assertEquals("ab\n", echo.toString());
        assertEquals(0, in.available());
        assertEquals('c', in.read());
        assertEquals(2, in.available());
        assertEquals(2, in.read(buf, 0, buf.length));
        assertEquals(-1, in.read(buf, 0, buf.length));
        assertEquals(-1, in.read());
        assertEquals("ab\ncd\n", echo.toString());
    }

    @Test
    public void testStdinBytesNormalizeLineEnds() {
        assertEquals("a\nb\nc\n", new String(JShellEngine.toStdinBytes("a\r\nb\rc")));
        assertEquals("a\n", new String(JShellEngine.toStdinBytes("a\n")));
        assertEquals(0, JShellEngine.toStdinBytes("").length);
        assertEquals(0, JShellEngine.toStdinBytes(null).length);
    }

    private static List<String> textsOfKind(RenderedOutput output, OutputStyleKind kind) {
        return output.getSpans().stream()
                .filter(s -> s.getKind() == kind)
                .map(s -> output.getText().substring(s.getStart(), s.getStart() + s.getLength()))
                .filter(t -> !t.startsWith("  out: "))
                .toList();
    }

    private static void assertSpansValid(RenderedOutput output) {
        int prevEnd = 0;
        int len = output.getText().length();
        for (OutputSpan span : output.getSpans()) {
            assertTrue("Span start must be >= prevEnd", span.getStart() >= prevEnd);
            assertTrue("Span length must be > 0", span.getLength() > 0);
            prevEnd = span.getStart() + span.getLength();
            assertTrue("Span end must be <= text length", prevEnd <= len);
        }
    }
}
