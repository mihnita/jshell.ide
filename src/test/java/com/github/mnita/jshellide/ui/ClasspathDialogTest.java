package com.github.mnita.jshellide.ui;

import static org.junit.Assert.assertEquals;

import com.github.mnita.jshellide.ui.ClasspathDialog.MergeResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

public class ClasspathDialogTest {

    @Test
    public void testNewVersionReplacesOldJarsOfSameCoordinate() {
        List<String> entries = new ArrayList<>(List.of("/my/folder", "/m2/lib-1.0.jar", "/m2/dep-1.0.jar"));
        Set<String> active = new LinkedHashSet<>(List.of("/my/folder", "/m2/lib-1.0.jar", "/m2/dep-1.0.jar"));
        Map<String, List<String>> byCoord = new LinkedHashMap<>();
        byCoord.put("x:lib:LATEST", List.of("/m2/lib-1.0.jar", "/m2/dep-1.0.jar"));

        // LATEST moved to 2.0, which still uses dep 1.0 and adds dep2
        MergeResult result = ClasspathDialog.mergeResolvedJars(entries, active, byCoord,
                "x:lib:LATEST", List.of("/m2/lib-2.0.jar", "/m2/dep-1.0.jar", "/m2/dep2-1.0.jar"));

        assertEquals(new MergeResult(2, 1), result);
        assertEquals(List.of("/my/folder", "/m2/dep-1.0.jar", "/m2/lib-2.0.jar", "/m2/dep2-1.0.jar"), entries);
        // Was in the classpath, so the new JARs are too
        assertEquals(Set.of("/my/folder", "/m2/dep-1.0.jar", "/m2/lib-2.0.jar", "/m2/dep2-1.0.jar"), active);
        assertEquals(List.of("/m2/lib-2.0.jar", "/m2/dep-1.0.jar", "/m2/dep2-1.0.jar"), byCoord.get("x:lib:LATEST"));
    }

    @Test
    public void testJarsOfOtherCoordinatesAreKept() {
        // Same artifact listed with other versions as separate coordinates: never touched
        List<String> entries = new ArrayList<>(List.of("/m2/icu-78.1.jar", "/m2/icu-79.1.jar", "/m2/shared.jar"));
        Set<String> active = new LinkedHashSet<>(List.of("/m2/icu-79.1.jar"));
        Map<String, List<String>> byCoord = new LinkedHashMap<>();
        byCoord.put("icu:icu:78.1", List.of("/m2/icu-78.1.jar", "/m2/shared.jar"));
        byCoord.put("icu:icu:[79,)", List.of("/m2/icu-79.1.jar", "/m2/shared.jar"));

        MergeResult result = ClasspathDialog.mergeResolvedJars(entries, active, byCoord,
                "icu:icu:[79,)", List.of("/m2/icu-80.1.jar"));

        // 79.1 replaced; shared.jar still used by 78.1; 78.1 untouched
        assertEquals(new MergeResult(1, 1), result);
        assertEquals(List.of("/m2/icu-78.1.jar", "/m2/shared.jar", "/m2/icu-80.1.jar"), entries);
        assertEquals(Set.of("/m2/icu-80.1.jar"), active);
    }

    @Test
    public void testFirstDownloadAndRedownload() {
        List<String> entries = new ArrayList<>();
        Set<String> active = new LinkedHashSet<>();
        Map<String, List<String>> byCoord = new LinkedHashMap<>();

        // First download: added, not in classpath (same as before)
        assertEquals(new MergeResult(2, 0), ClasspathDialog.mergeResolvedJars(
                entries, active, byCoord, "a:b:1.0", List.of("/m2/b-1.0.jar", "/m2/c.jar")));
        assertEquals(Set.of(), active);

        // User puts only one of them in the classpath; re-downloading the same thing changes nothing
        active.add("/m2/b-1.0.jar");
        assertEquals(new MergeResult(0, 0), ClasspathDialog.mergeResolvedJars(
                entries, active, byCoord, "a:b:1.0", List.of("/m2/b-1.0.jar", "/m2/c.jar")));
        assertEquals(List.of("/m2/b-1.0.jar", "/m2/c.jar"), entries);
        assertEquals(Set.of("/m2/b-1.0.jar"), active);
    }
}
