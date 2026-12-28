package com.github.mnita.jshellide.maven;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StableVersionFilterTest {

    @Test
    public void testPreReleaseVersions() {
        for (String version : new String[] {
                "2.1.0-alpha1", "2.1.0-ALPHA", "1.0-alpha-2", "1.0a1",
                "2.0.0-beta1", "1.0b2", "4.13-beta-3",
                "3.0.0-M1", "1.0-milestone-1",
                "2.0-RC1", "2.0.0.rc2", "1.0-CR1",
                "1.0-SNAPSHOT",
                "21-ea", "1.0-preview", "1.0-pre1", "1.0.dev3", "1.0-nightly"}) {
            assertTrue(version, StableVersionFilter.isPreRelease(version));
        }
    }

    @Test
    public void testStableVersions() {
        for (String version : new String[] {
                "2.0.17", "1", "1.7.36", "33.0.0-jre", "33.0.0-android",
                "5.3.0.Final", "2.0.0.RELEASE", "1.0-GA", "1.0-SP1", "r09",
                "20030203.000550", "1.0.0-incubating", "79.1", ""}) {
            assertFalse(version, StableVersionFilter.isPreRelease(version));
        }
        assertFalse(StableVersionFilter.isPreRelease(null));
    }
}
