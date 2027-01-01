package com.github.mnita.jshellide.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.github.mnita.jshellide.theme.TextMateTheme;
import com.github.mnita.jshellide.ui.ClasspathDialog;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.FontData;
import org.junit.Test;

public class EditorSettingsTest {

    @Test
    public void testDefaultSettingsAndConfigDir() {
        EditorSettings settings = new EditorSettings();
        assertFalse(settings.getFontName().isBlank());
        assertEquals(13, settings.getFontSize());
        assertEquals(SWT.NORMAL, settings.getFontStyle());
        assertTrue(settings.getConfigDir().toString().endsWith(
                ".config" + File.separator + "jshell-ide"));
        assertEquals("default-light.tmTheme", settings.getThemeName());
    }

    @Test
    public void testUpdateFromFontDataAndToFontData() {
        EditorSettings settings = new EditorSettings();
        FontData fd = new FontData("JetBrains Mono", 16, SWT.BOLD);
        settings.updateFromFontData(fd);

        assertEquals("JetBrains Mono", settings.getFontName());
        assertEquals(16, settings.getFontSize());
        assertEquals(SWT.BOLD, settings.getFontStyle());

        FontData roundTrip = settings.toFontData();
        assertEquals("JetBrains Mono", roundTrip.getName());
        assertEquals(16, roundTrip.getHeight());
        assertEquals(SWT.BOLD, roundTrip.getStyle());
    }

    @Test
    public void testSaveAndLoadSettingsWithRelativeThemeName() throws Exception {
        Path tempDir = Files.createTempDirectory("jshell-ide-config-test");
        try {
            EditorSettings s1 = new EditorSettings(tempDir);
            s1.ensureThemesDirSeeded();
            assertTrue(Files.isRegularFile(s1.getThemesDir().resolve("monokai-dark.tmTheme")));

            s1.setFontName("Courier New");
            s1.setFontSize(18);
            s1.setFontStyle(SWT.ITALIC);
            // Passing a path should strip directories and store only the relative filename
            s1.setThemeName("/any/folder/monokai-dark.tmTheme");
            assertEquals("monokai-dark.tmTheme", s1.getThemeName());
            s1.saveToFile(s1.getSettingsFile());

            EditorSettings s2 = new EditorSettings(tempDir);
            s2.loadFromFile(s2.getSettingsFile());
            assertEquals("Courier New", s2.getFontName());
            assertEquals(18, s2.getFontSize());
            assertEquals(SWT.ITALIC, s2.getFontStyle());
            assertEquals("monokai-dark.tmTheme", s2.getThemeName());

            TextMateTheme activeTheme = s2.loadActiveTheme();
            assertEquals("Monokai Dark", activeTheme.getName());
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void testLoadInitialScratchpadCodeFallbackAndDefaultJsh() throws Exception {
        Path tempDir = Files.createTempDirectory("jshell-ide-jsh-test");
        try {
            EditorSettings settings = new EditorSettings(tempDir);
            // Without default.jsh, should return fallback Hello world
            assertEquals(
                    "System.out.println(\"Hello world!\");",
                    settings.loadInitialScratchpadCode());

            // With default.jsh present in configDir, should load its contents
            String customDefault = "int customInit = 99;\nSystem.out.println(customInit);";
            Files.writeString(
                    settings.getDefaultScratchpadFile(), customDefault, StandardCharsets.UTF_8);
            assertEquals(customDefault, settings.loadInitialScratchpadCode());
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void testStdinTextRoundTrip() throws Exception {
        Path tempDir = Files.createTempDirectory("jshell-ide-stdin-test");
        try {
            EditorSettings settings = new EditorSettings(tempDir);
            assertEquals("", settings.loadStdinText());
            settings.saveStdinText("Mihai\n42\n");
            assertEquals("Mihai\n42\n", settings.loadStdinText());
            assertEquals("Mihai\n42\n", new EditorSettings(tempDir).loadStdinText());
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void testLoadInitialContentFromCliFileAndSave() throws Exception {
        Path tempDir = Files.createTempDirectory("jshell-ide-cli-test");
        try {
            EditorSettings settings = new EditorSettings(tempDir);
            Path cliFile = tempDir.resolve("myscript.jsh");

            // Non-existent CLI file starts empty, then saving creates it
            assertEquals("", settings.loadInitialContent(cliFile));

            String savedCode = "int x = 123;\nSystem.out.println(x);";
            EditorSettings.saveContentToFile(cliFile, savedCode);
            assertTrue(Files.isRegularFile(cliFile));
            assertEquals(savedCode, settings.loadInitialContent(cliFile));
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void testSaveAndLoadDependenciesAndClasspathState() throws Exception {
        Path tempDir = Files.createTempDirectory("jshell-ide-deps-test");
        try {
            EditorSettings s1 = new EditorSettings(tempDir);
            s1.setMavenCoordinates(List.of("junit:junit:4.13.2", "com.google.code.gson:gson:2.11.0"));
            s1.setClasspathEntries(List.of("/tmp/a.jar", "/tmp/b.jar", "/tmp/classes"));
            s1.setActiveClasspathEntries(List.of("/tmp/a.jar", "/tmp/classes"));
            s1.setMavenResolvedJars(java.util.Map.of(
                    "org.slf4j:slf4j-api:[1.7,2)", List.of("C:\\m2\\slf4j-api-1.7.36.jar")));
            s1.saveToFile(s1.getSettingsFile());

            EditorSettings s2 = new EditorSettings(tempDir);
            s2.loadFromFile(s2.getSettingsFile());
            assertEquals(
                    List.of("junit:junit:4.13.2", "com.google.code.gson:gson:2.11.0"),
                    s2.getMavenCoordinates());
            assertEquals(
                    List.of("/tmp/a.jar", "/tmp/b.jar", "/tmp/classes"),
                    s2.getClasspathEntries());
            assertEquals(
                    List.of("/tmp/a.jar", "/tmp/classes"),
                    s2.getActiveClasspathEntries());
            assertEquals(
                    java.util.Map.of("org.slf4j:slf4j-api:[1.7,2)", List.of("C:\\m2\\slf4j-api-1.7.36.jar")),
                    s2.getMavenResolvedJars());

            assertEquals("[✓] /tmp/a.jar", ClasspathDialog.formatListItem(true, "/tmp/a.jar"));
            assertEquals("[ ] /tmp/b.jar", ClasspathDialog.formatListItem(false, "/tmp/b.jar"));
            assertEquals("/tmp/a.jar", ClasspathDialog.stripMarker("[✓] /tmp/a.jar"));
            assertEquals("/tmp/b.jar", ClasspathDialog.stripMarker("[ ] /tmp/b.jar"));
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void testSaveAndLoadLiveEvaluationAndShowDiagSettings() throws Exception {
        Path tempDir = Files.createTempDirectory("jshell-ide-toggles-test");
        try {
            EditorSettings defaults = new EditorSettings(tempDir);
            assertTrue(defaults.isLiveEvaluationEnabled());
            assertTrue(defaults.isShowDiag());

            // Missing keys in properties should preserve current/default values
            defaults.fromProperties(new java.util.Properties());
            assertTrue(defaults.isLiveEvaluationEnabled());
            assertTrue(defaults.isShowDiag());

            defaults.setLiveEvaluationEnabled(false);
            defaults.setShowDiag(false);
            defaults.saveToFile(defaults.getSettingsFile());

            EditorSettings restored = new EditorSettings(tempDir);
            restored.loadFromFile(restored.getSettingsFile());
            assertFalse(restored.isLiveEvaluationEnabled());
            assertFalse(restored.isShowDiag());

            restored.setLiveEvaluationEnabled(true);
            restored.setShowDiag(true);
            restored.saveToFile(restored.getSettingsFile());

            EditorSettings restoredTrue = new EditorSettings(tempDir);
            restoredTrue.loadFromFile(restoredTrue.getSettingsFile());
            assertTrue(restoredTrue.isLiveEvaluationEnabled());
            assertTrue(restoredTrue.isShowDiag());
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void deleteRecursively(Path root) throws Exception {
        if (root != null && Files.exists(root)) {
            try (var stream = Files.walk(root)) {
                stream.sorted(Comparator.reverseOrder())
                        .map(Path::toFile)
                        .forEach(File::delete);
            }
        }
    }
}
