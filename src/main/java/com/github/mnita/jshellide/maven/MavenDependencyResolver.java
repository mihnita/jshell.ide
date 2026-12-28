package com.github.mnita.jshellide.maven;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.maven.repository.internal.MavenRepositorySystemUtils;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositoryException;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.connector.basic.BasicRepositoryConnectorFactory;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.DependencyFilter;
import org.eclipse.aether.impl.DefaultServiceLocator;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResult;
import org.eclipse.aether.resolution.VersionRangeRequest;
import org.eclipse.aether.resolution.VersionRangeResolutionException;
import org.eclipse.aether.resolution.VersionRangeResult;
import org.eclipse.aether.resolution.VersionRequest;
import org.eclipse.aether.resolution.VersionResult;
import org.eclipse.aether.spi.connector.RepositoryConnectorFactory;
import org.eclipse.aether.spi.connector.transport.TransporterFactory;
import org.eclipse.aether.transport.file.FileTransporterFactory;
import org.eclipse.aether.transport.http.HttpTransporterFactory;
import org.eclipse.aether.util.artifact.JavaScopes;
import org.eclipse.aether.util.filter.DependencyFilterUtils;
import org.eclipse.aether.util.version.GenericVersionScheme;
import org.eclipse.aether.version.InvalidVersionSpecificationException;
import org.eclipse.aether.version.Version;
import org.eclipse.aether.version.VersionScheme;

/**
 * Resolves and downloads Maven artifacts and their transitive dependencies
 * using the embedded Eclipse Maven Resolver (Aether).
 */
public class MavenDependencyResolver {

    private static final String DEFAULT_CENTRAL_URL = "https://repo.maven.apache.org/maven2/";
    private static final String DEPS_PREFIX = "//DEPS";
    private static final Pattern MIRROR_URL_PATTERN =
            Pattern.compile("<mirror>.*?<url>\\s*([^<\\s]+)\\s*</url>.*?</mirror>", Pattern.DOTALL);
    private static final VersionScheme VERSION_SCHEME = new GenericVersionScheme();
    private static final String LATEST = "LATEST";
    private static final String RELEASE = "RELEASE";

    /** Represents a single Maven dependency coordinate extracted from a {@code //DEPS} line. */
    public static final class DepsDirective {
        private final String coordinate;
        private final int startOffset;
        private final int endOffset;

        public DepsDirective(String coordinate, int startOffset, int endOffset) {
            this.coordinate = coordinate;
            this.startOffset = startOffset;
            this.endOffset = endOffset;
        }

        public String getCoordinate() {
            return coordinate;
        }

        public int getStartOffset() {
            return startOffset;
        }

        public int getEndOffset() {
            return endOffset;
        }
    }

    /** The result of resolving one Maven coordinate. */
    public static final class Resolution {
        private final String coordinate;
        private final String resolvedVersion;
        private final List<String> jars;

        public Resolution(String coordinate, String resolvedVersion, List<String> jars) {
            this.coordinate = coordinate;
            this.resolvedVersion = resolvedVersion;
            this.jars = Collections.unmodifiableList(new ArrayList<>(jars));
        }

        /** The coordinate as requested (possibly with a version range, {@code LATEST}, or {@code RELEASE}). */
        public String getCoordinate() {
            return coordinate;
        }

        /** The concrete version the coordinate resolved to. */
        public String getResolvedVersion() {
            return resolvedVersion;
        }

        /** Absolute paths of the resolved JARs (the artifact itself and its runtime dependencies). */
        public List<String> getJars() {
            return jars;
        }
    }

    private final File localRepoDir;
    private final List<RemoteRepository> remoteRepositories;
    private final RepositorySystem repoSystem;
    private final Map<String, List<String>> resolvedCache = new ConcurrentHashMap<>();

    public MavenDependencyResolver() {
        this(defaultLocalRepoDir(), discoverRemoteRepositories());
    }

    public MavenDependencyResolver(File localRepoDir, List<RemoteRepository> remoteRepositories) {
        this.localRepoDir = localRepoDir;
        this.remoteRepositories = new ArrayList<>(remoteRepositories);
        this.repoSystem = newRepositorySystem();
    }

    /**
     * Extracts all JBang-style {@code //DEPS} Maven coordinates declared at the beginning
     * of lines in {@code sourceText}, along with their character offsets in the document.
     */
    public static List<DepsDirective> extractDepsDirectives(String sourceText) {
        if (sourceText == null || sourceText.isEmpty()) {
            return Collections.emptyList();
        }
        List<DepsDirective> directives = new ArrayList<>();
        int length = sourceText.length();
        int lineStart = 0;

        while (lineStart < length) {
            int lineEnd = lineStart;
            while (lineEnd < length
                    && sourceText.charAt(lineEnd) != '\n'
                    && sourceText.charAt(lineEnd) != '\r') {
                lineEnd++;
            }

            String line = sourceText.substring(lineStart, lineEnd);
            if (line.startsWith(DEPS_PREFIX)
                    && (line.length() == DEPS_PREFIX.length()
                            || Character.isWhitespace(line.charAt(DEPS_PREFIX.length())))) {
                int remainderStart = lineStart + DEPS_PREFIX.length();
                for (int[] token : tokenizeDeps(line.substring(DEPS_PREFIX.length()))) {
                    int tokenStart = remainderStart + token[0];
                    int tokenEnd = remainderStart + token[1];
                    directives.add(new DepsDirective(
                            sourceText.substring(tokenStart, tokenEnd), tokenStart, tokenEnd));
                }
            }

            if (lineEnd < length && sourceText.charAt(lineEnd) == '\r') {
                lineEnd++;
            }
            if (lineEnd < length && sourceText.charAt(lineEnd) == '\n') {
                lineEnd++;
            }
            lineStart = lineEnd;
        }
        return directives;
    }

    /**
     * Splits the text after {@code //DEPS} into coordinates, separated by whitespace or commas.
     * Commas inside a version range ({@code [1.0,2.0)}) are part of the coordinate.
     *
     * @return {@code [start, end)} offsets of each token, relative to {@code text}
     */
    private static List<int[]> tokenizeDeps(String text) {
        List<int[]> tokens = new ArrayList<>();
        int tokenStart = -1;
        int rangeDepth = 0;
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : ' ';
            boolean separator = Character.isWhitespace(c)
                    || (c == ',' && rangeDepth == 0 && !isBetweenRanges(text, i));
            if (separator) {
                if (tokenStart >= 0) {
                    tokens.add(new int[] {tokenStart, i});
                    tokenStart = -1;
                }
                rangeDepth = 0;
                continue;
            }
            if (tokenStart < 0) {
                tokenStart = i;
            }
            if (c == '[' || c == '(') {
                rangeDepth++;
            } else if ((c == ']' || c == ')') && rangeDepth > 0) {
                rangeDepth--;
            }
        }
        return tokens;
    }

    /** A comma joining two ranges of a multi-range version, as in {@code (,2.0],[3.0,)}. */
    private static boolean isBetweenRanges(String text, int commaIndex) {
        if (commaIndex == 0 || commaIndex + 1 >= text.length()) {
            return false;
        }
        char before = text.charAt(commaIndex - 1);
        char after = text.charAt(commaIndex + 1);
        return (before == ']' || before == ')') && (after == '[' || after == '(');
    }

    /**
     * Returns {@code true} for versions that are not a fixed version: a range
     * ({@code [1.0,2.0)}, {@code [1,)}, ...) or the {@code LATEST} / {@code RELEASE} meta-versions.
     */
    public static boolean isDynamicVersion(String version) {
        return isMetaVersion(version) || isVersionRange(version);
    }

    /** Returns {@code true} if the coordinate is valid and has a dynamic version (see {@link #isDynamicVersion}). */
    public static boolean isDynamicCoordinate(String coordinate) {
        if (!isValidCoordinate(coordinate)) {
            return false;
        }
        return isDynamicVersion(new DefaultArtifact(coordinate.trim()).getVersion());
    }

    private static boolean isMetaVersion(String version) {
        return LATEST.equals(version) || RELEASE.equals(version);
    }

    private static boolean isVersionRange(String version) {
        return version != null && (version.startsWith("[") || version.startsWith("("));
    }

    /**
     * Validates whether a Maven coordinate string has a valid format
     * ({@code groupId:artifactId:version} or {@code groupId:artifactId:ext:version}
     * or {@code groupId:artifactId:ext:classifier:version}).
     */
    public static boolean isValidCoordinate(String coordinate) {
        if (coordinate == null || coordinate.isBlank()) {
            return false;
        }
        String trimmed = coordinate.trim();
        String[] parts = trimmed.split(":");
        if (parts.length < 3 || parts.length > 5) {
            return false;
        }
        for (String part : parts) {
            if (part.isBlank()) {
                return false;
            }
        }
        try {
            String version = new DefaultArtifact(trimmed).getVersion();
            if (!isMetaVersion(version)) {
                // Rejects malformed versions / ranges, e.g. "[1," or "[2,1)"
                VERSION_SCHEME.parseVersionConstraint(version);
            }
            return true;
        } catch (IllegalArgumentException | InvalidVersionSpecificationException e) {
            return false;
        }
    }

    /**
     * Checks whether the primary artifact for the given Maven coordinate is already
     * downloaded in the local Maven repository ({@code ~/.m2/repository}) without
     * making any network requests.
     *
     * <p>For a dynamic version (range, {@code LATEST}, {@code RELEASE}) this checks the version
     * it resolves to using the repository metadata cached by a previous download
     * (see {@link #resolveVersionOffline}).
     */
    public boolean isCoordinateDownloaded(String coordinate) {
        String version = resolveVersionOffline(coordinate);
        if (version == null) {
            return false;
        }
        try {
            Artifact artifact = new DefaultArtifact(coordinate.trim()).setVersion(version);
            DefaultRepositorySystemSession session = newSession(true, false);
            String relativePath = session.getLocalRepositoryManager().getPathForLocalArtifact(artifact);
            if (relativePath == null || relativePath.isBlank()) {
                return false;
            }
            File localFile = new File(localRepoDir, relativePath);
            return localFile.isFile();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Resolves a single Maven coordinate (and its transitive runtime dependencies)
     * and returns the absolute file paths of all resolved JARs.
     */
    public List<String> resolveCoordinate(String coordinate) throws RepositoryException {
        return resolveCoordinates(Collections.singletonList(coordinate));
    }

    /**
     * Resolves multiple Maven coordinates (and their transitive runtime dependencies)
     * and returns a deduplicated list of absolute JAR paths.
     */
    public List<String> resolveCoordinates(List<String> coordinates) throws RepositoryException {
        Set<String> resolvedPaths = new LinkedHashSet<>();
        for (Resolution resolution : resolve(coordinates, false)) {
            resolvedPaths.addAll(resolution.getJars());
        }
        return new ArrayList<>(resolvedPaths);
    }

    /**
     * Resolves multiple Maven coordinates (and their transitive runtime dependencies).
     *
     * <p>Dynamic versions are resolved to the highest matching stable version
     * (see {@link #selectVersion}), and pre-release versions are also excluded from
     * version ranges in transitive dependencies (see {@link StableVersionFilter}).
     *
     * @param coordinates the coordinates to resolve; blank entries are ignored
     * @param refreshMetadata if {@code true}, the repository metadata used to resolve dynamic
     *     versions is downloaded again; otherwise it is refreshed at most once a day
     * @return one result per (non-blank) coordinate, in the same order
     * @throws RepositoryException if any coordinate fails to resolve
     */
    public List<Resolution> resolve(List<String> coordinates, boolean refreshMetadata)
            throws RepositoryException {
        if (coordinates == null || coordinates.isEmpty()) {
            return Collections.emptyList();
        }

        List<Resolution> results = new ArrayList<>();
        DefaultRepositorySystemSession session = null;
        DependencyFilter classpathFilter =
                DependencyFilterUtils.classpathFilter(JavaScopes.COMPILE, JavaScopes.RUNTIME);

        for (String coord : coordinates) {
            if (coord == null || coord.isBlank()) {
                continue;
            }
            String trimmed = coord.trim();
            Artifact artifact = new DefaultArtifact(trimmed);
            // Dynamic versions are not cached: what they resolve to can change
            boolean dynamic = isDynamicVersion(artifact.getVersion());
            if (!dynamic) {
                List<String> cached = resolvedCache.get(trimmed);
                if (cached != null && allFilesExist(cached)) {
                    results.add(new Resolution(trimmed, artifact.getVersion(), cached));
                    continue;
                }
            }

            if (session == null) {
                session = newSession(false, refreshMetadata);
            }

            String version = selectVersion(session, artifact);
            artifact = artifact.setVersion(version);
            CollectRequest collectRequest = new CollectRequest();
            collectRequest.setRoot(new Dependency(artifact, JavaScopes.COMPILE));
            for (RemoteRepository repo : remoteRepositories) {
                collectRequest.addRepository(repo);
            }

            DependencyRequest dependencyRequest =
                    new DependencyRequest(collectRequest, classpathFilter);
            DependencyResult result = repoSystem.resolveDependencies(session, dependencyRequest);
            List<String> singleCoordPaths = new ArrayList<>();
            for (ArtifactResult artifactResult : result.getArtifactResults()) {
                if (artifactResult.getArtifact() != null
                        && artifactResult.getArtifact().getFile() != null) {
                    singleCoordPaths.add(artifactResult.getArtifact().getFile().getAbsolutePath());
                }
            }
            if (!dynamic && !singleCoordPaths.isEmpty()) {
                resolvedCache.put(trimmed, Collections.unmodifiableList(singleCoordPaths));
            }
            results.add(new Resolution(trimmed, version, singleCoordPaths));
        }
        return results;
    }

    /**
     * Returns the concrete version a coordinate resolves to, without any network access.
     *
     * <p>For a fixed version that is the version itself. For a dynamic version it is
     * computed from the repository metadata cached in the local repository by a previous
     * download, and is {@code null} if there is no such metadata (never downloaded).
     *
     * @return the concrete version, or {@code null} if the coordinate is invalid or the
     *     version cannot be determined offline
     */
    public String resolveVersionOffline(String coordinate) {
        if (!isValidCoordinate(coordinate)) {
            return null;
        }
        Artifact artifact = new DefaultArtifact(coordinate.trim());
        if (!isDynamicVersion(artifact.getVersion())) {
            return artifact.getVersion();
        }
        try {
            return selectVersion(newSession(true, false), artifact);
        } catch (RepositoryException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Picks the concrete version for an artifact.
     * <ul>
     *   <li>A fixed version is returned as is (so pre-releases can be requested explicitly).</li>
     *   <li>For a range, the highest stable version in the range, or the highest version
     *       if the range contains only pre-releases.</li>
     *   <li>For {@code LATEST} / {@code RELEASE}, the release declared in the repository
     *       metadata if it is stable. Otherwise the highest stable version below it.
     *       This avoids both pre-releases (sometimes declared as the release) and odd
     *       old versions that sort as the highest (for example {@code commons-io:20030203.000550}).</li>
     * </ul>
     */
    private String selectVersion(DefaultRepositorySystemSession session, Artifact artifact)
            throws RepositoryException {
        String version = artifact.getVersion();
        if (isMetaVersion(version)) {
            VersionResult declared = repoSystem.resolveVersion(
                    session, new VersionRequest(artifact, remoteRepositories, null));
            String declaredVersion = declared.getVersion();
            if (!StableVersionFilter.isPreRelease(declaredVersion)) {
                return declaredVersion;
            }
            String stable = selectFromRange(
                    session, artifact.setVersion("[0," + declaredVersion + "]"), false);
            return stable != null ? stable : declaredVersion;
        }
        if (isVersionRange(version)) {
            return selectFromRange(session, artifact, true);
        }
        return version;
    }

    /**
     * Returns the highest stable version in the artifact's version range,
     * or the highest version if there are only pre-releases.
     *
     * @param failIfEmpty whether to throw (or return {@code null}) when no version matches
     */
    private String selectFromRange(
            DefaultRepositorySystemSession session, Artifact artifact, boolean failIfEmpty)
            throws VersionRangeResolutionException {
        VersionRangeResult rangeResult = repoSystem.resolveVersionRange(
                session, new VersionRangeRequest(artifact, remoteRepositories, null));
        List<Version> versions = rangeResult.getVersions(); // ascending order
        if (versions.isEmpty()) {
            if (!failIfEmpty) {
                return null;
            }
            StringBuilder message = new StringBuilder("No versions of ")
                    .append(artifact.getGroupId()).append(':').append(artifact.getArtifactId())
                    .append(" match ").append(artifact.getVersion());
            for (Exception e : rangeResult.getExceptions()) {
                message.append("; ").append(e.getMessage());
            }
            throw new VersionRangeResolutionException(rangeResult, message.toString());
        }
        for (int i = versions.size() - 1; i >= 0; i--) {
            String candidate = versions.get(i).toString();
            if (!StableVersionFilter.isPreRelease(candidate)) {
                return candidate;
            }
        }
        return versions.get(versions.size() - 1).toString();
    }

    private static boolean allFilesExist(List<String> paths) {
        if (paths.isEmpty()) {
            return false;
        }
        for (String path : paths) {
            if (!new File(path).isFile()) {
                return false;
            }
        }
        return true;
    }

    public File getLocalRepoDir() {
        return localRepoDir;
    }

    public List<RemoteRepository> getRemoteRepositories() {
        return Collections.unmodifiableList(remoteRepositories);
    }

    /**
     * @param offline no network access: only the local repository (and the metadata cached in it)
     * @param alwaysUpdate check the remote repositories for updated metadata on every request,
     *     instead of at most once a day
     */
    private DefaultRepositorySystemSession newSession(boolean offline, boolean alwaysUpdate) {
        DefaultRepositorySystemSession session = MavenRepositorySystemUtils.newSession();
        LocalRepository localRepo = new LocalRepository(localRepoDir);
        session.setLocalRepositoryManager(repoSystem.newLocalRepositoryManager(session, localRepo));
        // Exclude alpha, beta, etc. when resolving version ranges of transitive dependencies
        session.setVersionFilter(StableVersionFilter.INSTANCE);
        session.setOffline(offline);
        if (alwaysUpdate) {
            session.setUpdatePolicy(RepositoryPolicy.UPDATE_POLICY_ALWAYS);
        }
        return session;
    }

    @SuppressWarnings("deprecation")
    private static RepositorySystem newRepositorySystem() {
        DefaultServiceLocator locator = MavenRepositorySystemUtils.newServiceLocator();
        locator.addService(RepositoryConnectorFactory.class, BasicRepositoryConnectorFactory.class);
        locator.addService(TransporterFactory.class, FileTransporterFactory.class);
        locator.addService(TransporterFactory.class, HttpTransporterFactory.class);
        RepositorySystem system = locator.getService(RepositorySystem.class);
        if (system == null) {
            throw new IllegalStateException("Failed to initialize Eclipse Maven RepositorySystem");
        }
        return system;
    }

    private static File defaultLocalRepoDir() {
        String userHome = System.getProperty("user.home", ".");
        return new File(userHome, ".m2/repository");
    }

    private static List<RemoteRepository> discoverRemoteRepositories() {
        List<RemoteRepository> repos = new ArrayList<>();
        List<Path> settingsFiles = List.of(
                Path.of(System.getProperty("user.home", "."), ".m2", "settings.xml"),
                Path.of("/etc/maven/airlock-settings.xml"));

        int idx = 1;
        for (Path settingsPath : settingsFiles) {
            if (Files.isRegularFile(settingsPath)) {
                try {
                    String xml = Files.readString(settingsPath);
                    Matcher matcher = MIRROR_URL_PATTERN.matcher(xml);
                    while (matcher.find()) {
                        String url = matcher.group(1).trim();
                        if (!url.isEmpty()) {
                            repos.add(new RemoteRepository.Builder(
                                    "mirror-" + idx++, "default", url).build());
                        }
                    }
                } catch (Exception ignored) {
                    // Fall back to default central repo
                }
            }
        }

        repos.add(new RemoteRepository.Builder("central", "default", DEFAULT_CENTRAL_URL).build());
        return repos;
    }
}
