package com.github.mnita.jshellide.maven;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.eclipse.aether.collection.DependencyCollectionContext;
import org.eclipse.aether.collection.VersionFilter;
import org.eclipse.aether.version.Version;

/**
 * A {@link VersionFilter} that excludes pre-release versions (alpha, beta, milestone,
 * release candidate, snapshot, preview, early access, dev) when resolving version ranges.
 *
 * <p>Pre-release versions are only removed if at least one stable version remains,
 * so that a range that only matches pre-release versions still resolves.
 *
 * <p>Exact versions are not ranges, so they are never filtered: a pre-release
 * can still be requested explicitly (for example {@code org.slf4j:slf4j-api:2.1.0-alpha1}).
 */
public final class StableVersionFilter implements VersionFilter {

    public static final StableVersionFilter INSTANCE = new StableVersionFilter();

    /**
     * Qualifiers marking a pre-release. Single letters (a, b, m) are the short forms Maven
     * itself understands ({@code 1.0b2}, {@code 1.0-M1}).
     * Note that {@code sp}, {@code ga}, {@code final}, {@code release}, {@code jre}, etc. are stable.
     */
    private static final Set<String> PRE_RELEASE_QUALIFIERS = Set.of(
            "alpha", "a",
            "beta", "b",
            "milestone", "m",
            "rc", "cr",
            "snapshot",
            "preview", "pre",
            "ea",
            "dev",
            "nightly");

    private StableVersionFilter() {
    }

    /**
     * Returns {@code true} if the version looks like a pre-release
     * (for example {@code 2.1.0-alpha1}, {@code 1.0b2}, {@code 3.0.0-M1}, {@code 2.0-RC1},
     * {@code 1.0-SNAPSHOT}).
     */
    public static boolean isPreRelease(String version) {
        if (version == null || version.isBlank()) {
            return false;
        }
        for (String token : tokenize(version.toLowerCase(Locale.ROOT))) {
            if (PRE_RELEASE_QUALIFIERS.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /** Splits on separators ({@code . - _ +}) and on transitions between digits and letters. */
    private static List<String> tokenize(String version) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < version.length(); i++) {
            char c = version.charAt(i);
            if (c == '.' || c == '-' || c == '_' || c == '+') {
                flush(current, tokens);
                continue;
            }
            if (current.length() > 0
                    && Character.isDigit(c) != Character.isDigit(current.charAt(current.length() - 1))) {
                flush(current, tokens);
            }
            current.append(c);
        }
        flush(current, tokens);
        return tokens;
    }

    private static void flush(StringBuilder current, List<String> tokens) {
        if (current.length() > 0) {
            tokens.add(current.toString());
            current.setLength(0);
        }
    }

    @Override
    public void filterVersions(VersionFilterContext context) {
        boolean anyStable = false;
        for (Version version : context) {
            if (!isPreRelease(version.toString())) {
                anyStable = true;
                break;
            }
        }
        if (!anyStable) {
            return; // Only pre-releases match: keep them, better than failing to resolve
        }
        for (Iterator<Version> it = context.iterator(); it.hasNext(); ) {
            if (isPreRelease(it.next().toString())) {
                it.remove();
            }
        }
    }

    @Override
    public VersionFilter deriveChildFilter(DependencyCollectionContext context) {
        return this;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof StableVersionFilter;
    }

    @Override
    public int hashCode() {
        return StableVersionFilter.class.hashCode();
    }
}
