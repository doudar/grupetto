package com.spop.poverlay.releases

import org.junit.Assert.*
import org.junit.Test

class ReleaseTest {
    @Test fun showsOnlyChangesFromTheReleaseWorkflowTemplate() {
        val body = listOf("## Grupetto Release v1.2.3", "**Version:** v1.2.3",
            "### Changes", "- First change", "- Second change", "", "### Installation", "Download the APK.")
        assertEquals("• First change\n• Second change", releaseNotes(body.joinToString("\r\n")))
    }

    @Test fun preservesStandaloneNotesAndHandlesMissingNotes() {
        assertEquals("An easier setup.\n\nMore detail.", releaseNotes("An easier setup.\n\nMore detail."))
        assertEquals("", releaseNotes(null))
        assertEquals("", releaseNotes("  \n "))
    }

    @Test fun onlyStrictlyNewerStableVersionsAreOffered() {
        assertTrue(isNewerRelease("v0.10.0", "v0.9.99"))
        assertFalse(isNewerRelease("v0.0.9", "v0.0.10"))
        assertFalse(isNewerRelease("v1.0.0", "v1.0.0"))
        assertFalse(isNewerRelease("v1.0.0-rc1", "v0.9.0"))
        assertFalse(isNewerRelease("v0.0.1", "1.0"))
        assertTrue(isNewerRelease("v0.0.2", "1.0"))
    }

    @Test fun requiresTheOfficialAssetForTheSelectedTag() {
        val tag = "v1.2.3"
        val name = "grupetto-$tag.apk"
        val url = "https://github.com/doudar/grupetto/releases/download/$tag/$name"
        assertEquals(ReleaseApk(url, 123), officialReleaseApk(tag, name, url, 123))
        assertNull(officialReleaseApk(tag, name, url.replace("doudar", "fork"), 123))
        assertNull(officialReleaseApk(tag, name, url.replace("https:", "http:"), 123))
        assertNull(officialReleaseApk(tag, "app-debug.apk", url, 123))
        assertNull(officialReleaseApk("v1.2.4", name, url, 123))
        assertNull(officialReleaseApk(tag, name, url, 0))
    }
}
