package com.github.mnita.jshellide.maven;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.github.mnita.jshellide.engine.JShellEngine;
import com.github.mnita.jshellide.engine.JShellEngine.EvaluationResult;
import com.github.mnita.jshellide.maven.MavenDependencyResolver.DepsDirective;
import com.github.mnita.jshellide.maven.MavenDependencyResolver.Resolution;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.aether.RepositoryException;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.junit.Test;

public class MavenDependencyResolverTest {

    @Test
    public void testExtractDepsDirectives() {
        String source = """
                //DEPS junit:junit:4.13.2
                //DEPS org.hamcrest:hamcrest-core:1.3, com.google.code.gson:gson:2.11.0
                  //DEPS ignored:because:indented
                //DEPS-not-a-directive foo:bar:1.0
                int x = 1;
                """;
        List<DepsDirective> directives = MavenDependencyResolver.extractDepsDirectives(source);
        assertEquals(3, directives.size());

        assertEquals("junit:junit:4.13.2", directives.get(0).getCoordinate());
        assertEquals(
                "junit:junit:4.13.2",
                source.substring(directives.get(0).getStartOffset(), directives.get(0).getEndOffset()));

        assertEquals("org.hamcrest:hamcrest-core:1.3", directives.get(1).getCoordinate());
        assertEquals(
                "org.hamcrest:hamcrest-core:1.3",
                source.substring(directives.get(1).getStartOffset(), directives.get(1).getEndOffset()));

        assertEquals("com.google.code.gson:gson:2.11.0", directives.get(2).getCoordinate());
        assertEquals(
                "com.google.code.gson:gson:2.11.0",
                source.substring(directives.get(2).getStartOffset(), directives.get(2).getEndOffset()));
    }

    @Test
    public void testExtractDepsDirectivesWithVersionRanges() {
        String source = "//DEPS a.b:c:[1,2), d.e:f:[1.0,) g.h:i:LATEST,j.k:l:(,2.0],[3.0,)\n"
                + "//DEPS m.n:o:[1,\n";
        List<DepsDirective> directives = MavenDependencyResolver.extractDepsDirectives(source);
        assertEquals(5, directives.size());
        String[] expected = {"a.b:c:[1,2)", "d.e:f:[1.0,)", "g.h:i:LATEST", "j.k:l:(,2.0],[3.0,)", "m.n:o:[1,"};
        for (int i = 0; i < expected.length; i++) {
            DepsDirective directive = directives.get(i);
            assertEquals(expected[i], directive.getCoordinate());
            assertEquals(expected[i],
                    source.substring(directive.getStartOffset(), directive.getEndOffset()));
        }
        // The unterminated range is reported as invalid instead of being split
        assertFalse(MavenDependencyResolver.isValidCoordinate(directives.get(4).getCoordinate()));
    }

    @Test
    public void testCoordinateValidation() {
        assertTrue(MavenDependencyResolver.isValidCoordinate("com.google.code.gson:gson:2.11.0"));
        assertTrue(MavenDependencyResolver.isValidCoordinate("junit:junit:4.13.2"));
        assertFalse(MavenDependencyResolver.isValidCoordinate(""));
        assertFalse(MavenDependencyResolver.isValidCoordinate("invalid-coordinate"));
        assertFalse(MavenDependencyResolver.isValidCoordinate("only:two"));

        assertTrue(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:[1,)"));
        assertTrue(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:[1.7,2.0)"));
        assertTrue(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:(,2.0],[3.0,)"));
        assertTrue(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:LATEST"));
        assertTrue(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:RELEASE"));
        assertFalse(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:[1,"));
        assertFalse(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:[1,2"));
        assertFalse(MavenDependencyResolver.isValidCoordinate("org.slf4j:slf4j-api:[2,1)"));
    }

    @Test
    public void testDynamicVersionDetection() {
        assertTrue(MavenDependencyResolver.isDynamicVersion("[1,)"));
        assertTrue(MavenDependencyResolver.isDynamicVersion("(,2.0]"));
        assertTrue(MavenDependencyResolver.isDynamicVersion("LATEST"));
        assertTrue(MavenDependencyResolver.isDynamicVersion("RELEASE"));
        assertFalse(MavenDependencyResolver.isDynamicVersion("2.0.17"));
        assertFalse(MavenDependencyResolver.isDynamicVersion("latest"));
        assertTrue(MavenDependencyResolver.isDynamicCoordinate("a.b:c:[1,2)"));
        assertFalse(MavenDependencyResolver.isDynamicCoordinate("a.b:c:1.0"));
        assertFalse(MavenDependencyResolver.isDynamicCoordinate("a.b:c:[1,"));
    }

    /**
     * Resolves dynamic versions against a fake remote repository:
     * test.dyn:lib has 1.0, 1.1, 2.0-beta1, 2.0, 2.1-alpha1 (declared as the latest release),
     * and lib 2.0 depends on test.dyn:dep:[1,), which has 1.0 and 1.1-rc1.
     */
    @Test
    public void testResolveDynamicVersionsSkippingPreReleases() throws Exception {
        Path root = Files.createTempDirectory("jshell-ide-dyn-test");
        try {
            Path remote = root.resolve("remote");
            writeArtifact(remote, "lib", "1.0", null);
            writeArtifact(remote, "lib", "1.1", null);
            writeArtifact(remote, "lib", "2.0-beta1", null);
            writeArtifact(remote, "lib", "2.0", "[1,)");
            writeArtifact(remote, "lib", "2.1-alpha1", null);
            writeMetadata(remote, "lib", "2.1-alpha1", "1.0", "1.1", "2.0-beta1", "2.0", "2.1-alpha1");
            writeArtifact(remote, "dep", "1.0", null);
            writeArtifact(remote, "dep", "1.1-rc1", null);
            writeMetadata(remote, "dep", "1.1-rc1", "1.0", "1.1-rc1");

            // No checksum files in the fake repository
            RepositoryPolicy policy = new RepositoryPolicy(
                    true, RepositoryPolicy.UPDATE_POLICY_DAILY, RepositoryPolicy.CHECKSUM_POLICY_IGNORE);
            RemoteRepository fileRemote = new RemoteRepository.Builder(
                    "fake", "default", remote.toUri().toString()).setPolicy(policy).build();
            MavenDependencyResolver resolver =
                    new MavenDependencyResolver(root.resolve("local").toFile(), List.of(fileRemote));

            // Never downloaded: the version is not known offline
            assertFalse(resolver.isCoordinateDownloaded("test.dyn:lib:LATEST"));
            assertEquals(null, resolver.resolveVersionOffline("test.dyn:lib:LATEST"));

            // 2.0-beta1 is in [1,2) (it sorts before 2.0), but it is a pre-release
            assertEquals("1.1", resolveOne(resolver, "test.dyn:lib:[1,2)").getResolvedVersion());

            // The declared release is an alpha: take the highest stable version below it.
            // The [1,) range of the transitive dependency also skips the release candidate.
            for (String coord : new String[] {"test.dyn:lib:[1,)", "test.dyn:lib:LATEST", "test.dyn:lib:RELEASE"}) {
                Resolution resolution = resolveOne(resolver, coord);
                assertEquals(coord, "2.0", resolution.getResolvedVersion());
                assertEquals(coord, 2, resolution.getJars().size());
                assertTrue(resolution.getJars().get(0).endsWith("lib-2.0.jar"));
                assertTrue(resolution.getJars().get(1).endsWith("dep-1.0.jar"));
            }

            // Only pre-releases in the range: use them rather than failing
            assertEquals("2.1-alpha1",
                    resolveOne(resolver, "test.dyn:lib:[2.1-alpha1,3)").getResolvedVersion());
            // An exact pre-release version is used as is
            assertEquals("2.0-beta1", resolveOne(resolver, "test.dyn:lib:2.0-beta1").getResolvedVersion());

            // Now known offline, from the cached metadata
            assertTrue(resolver.isCoordinateDownloaded("test.dyn:lib:LATEST"));
            assertEquals("2.0", resolver.resolveVersionOffline("test.dyn:lib:LATEST"));
            assertEquals("1.1", resolver.resolveVersionOffline("test.dyn:lib:[1,2)"));

            try {
                resolver.resolveCoordinate("test.dyn:lib:[3,)");
                org.junit.Assert.fail("Expected no version to match [3,)");
            } catch (RepositoryException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("No versions of test.dyn:lib match [3,)"));
            }
        } finally {
            try (var paths = Files.walk(root)) {
                paths.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static Resolution resolveOne(MavenDependencyResolver resolver, String coord) throws Exception {
        List<Resolution> resolutions = resolver.resolve(List.of(coord), true);
        assertEquals(1, resolutions.size());
        return resolutions.get(0);
    }

    private static void writeArtifact(Path remote, String artifactId, String version, String depRange)
            throws Exception {
        Path dir = remote.resolve("test/dyn/" + artifactId + "/" + version);
        Files.createDirectories(dir);
        String deps = depRange == null ? "" : "<dependencies><dependency><groupId>test.dyn</groupId>"
                + "<artifactId>dep</artifactId><version>" + depRange + "</version></dependency></dependencies>";
        Files.writeString(dir.resolve(artifactId + "-" + version + ".pom"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test.dyn</groupId>"
                        + "<artifactId>" + artifactId + "</artifactId><version>" + version + "</version>"
                        + deps + "</project>");
        Files.writeString(dir.resolve(artifactId + "-" + version + ".jar"), "fake jar");
    }

    private static void writeMetadata(Path remote, String artifactId, String release, String... versions)
            throws Exception {
        StringBuilder xml = new StringBuilder("<metadata><groupId>test.dyn</groupId><artifactId>")
                .append(artifactId).append("</artifactId><versioning><latest>").append(release)
                .append("</latest><release>").append(release).append("</release><versions>");
        for (String version : versions) {
            xml.append("<version>").append(version).append("</version>");
        }
        xml.append("</versions><lastUpdated>20250101000000</lastUpdated></versioning></metadata>");
        Files.writeString(remote.resolve("test/dyn/" + artifactId + "/maven-metadata.xml"), xml.toString());
    }

    @Test
    public void testIsCoordinateDownloaded() {
        MavenDependencyResolver resolver = new MavenDependencyResolver();
        assertTrue(resolver.isCoordinateDownloaded("junit:junit:4.13.2"));
        assertFalse(resolver.isCoordinateDownloaded("com.example.nonexistent:missing-artifact:9.9.9"));
        assertFalse(resolver.isCoordinateDownloaded("invalid"));
    }

    @Test
    public void testResolveArtifactAndUseInJShellEngine() throws Exception {
        MavenDependencyResolver resolver = new MavenDependencyResolver();
        List<String> jars = resolver.resolveCoordinate("junit:junit:4.13.2");
        assertFalse("Expected resolved JARs for junit:junit:4.13.2", jars.isEmpty());
        for (String jarPath : jars) {
            assertTrue("Resolved JAR should exist on disk: " + jarPath, new File(jarPath).isFile());
        }

        try (JShellEngine engine = new JShellEngine()) {
            engine.setClasspathEntries(jars);
            EvaluationResult eval = engine.evaluateScratchpad("""
                    import org.junit.Assert;
                    Assert.assertEquals(4, 2 + 2);
                    "JUnit loaded ok"
                    """);
            assertTrue(eval.getDiagnostics().isEmpty());
            assertEquals("\"JUnit loaded ok\"", eval.getSnippetResults().get(2).getValue());
        }
    }

    @Test
    public void testDownloadArtifactIntoCleanLocalRepository() throws Exception {
        Path tempLocalRepo = Files.createTempDirectory("jshell-ide-m2-test");
        try {
            File sourceRepoDir = new MavenDependencyResolver().getLocalRepoDir();
            RemoteRepository fileRemote = new RemoteRepository.Builder(
                    "local-mirror", "default", sourceRepoDir.toURI().toString()).build();
            MavenDependencyResolver cleanResolver =
                    new MavenDependencyResolver(tempLocalRepo.toFile(), List.of(fileRemote));

            assertFalse(cleanResolver.isCoordinateDownloaded("org.hamcrest:hamcrest-core:1.3"));
            List<String> downloadedJars =
                    cleanResolver.resolveCoordinate("org.hamcrest:hamcrest-core:1.3");
            assertFalse(downloadedJars.isEmpty());
            assertTrue(cleanResolver.isCoordinateDownloaded("org.hamcrest:hamcrest-core:1.3"));
            for (String jar : downloadedJars) {
                assertTrue(jar.startsWith(tempLocalRepo.toAbsolutePath().toString()));
                assertTrue(new File(jar).isFile());
            }
        } finally {
            Files.walk(tempLocalRepo)
                    .sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> p.toFile().delete());
        }
    }
}
