package ru.skytranslate.core.update;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VersionCompareTest {
	@Test
	void comparesSemverAndAlphaNumbers() {
		assertTrue(VersionCompare.isNewer("0.1.0-alpha.10", "0.1.0-alpha.8"));
		assertTrue(VersionCompare.isNewer("v0.1.0-alpha.8", "0.1.0-alpha.7"));
		assertFalse(VersionCompare.isNewer("0.1.0-alpha.7", "0.1.0-alpha.8"));
		assertFalse(VersionCompare.isNewer("v0.1.0-alpha.8", "0.1.0-alpha.8"));
		assertTrue(VersionCompare.isNewer("0.1.1", "0.1.0-alpha.9"));
		assertTrue(VersionCompare.isNewer("0.1.0", "0.1.0-alpha.9"));
		assertTrue(VersionCompare.isNewer("1.0.0", "0.9.9"));
		assertTrue(VersionCompare.isNewer("0.1.0-beta.1", "0.1.0-alpha.9"));
		assertFalse(VersionCompare.isNewer("not-a-version", "0.1.0-alpha.8"));
	}

	@Test
	void cleansTagPrefixAndBuildMetadata() {
		assertEquals("0.1.0-alpha.8", VersionCompare.clean("v0.1.0-alpha.8+build.5"));
		assertEquals(0, VersionCompare.compare("V0.1.0-alpha.08", "0.1.0-alpha.8"));
	}
}
