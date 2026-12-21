package tinkersnook.wisian

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.AppVersion

class AppVersionTest {
    @Test fun readsNumbersFromTagsAndNames() {
        assertEquals(listOf(1, 0, 1), AppVersion.numbers("v1.0.1"))
        assertEquals(listOf(1, 0), AppVersion.numbers("1.0"))
        assertEquals(listOf(2, 10), AppVersion.numbers("V2.10-beta"))
        assertEquals(emptyList<Int>(), AppVersion.numbers("latest"))
        assertEquals(emptyList<Int>(), AppVersion.numbers(""))
    }

    @Test fun higherTagIsNewer() {
        assertTrue(AppVersion.isNewer("v1.0.1", "1.0"))
        assertTrue(AppVersion.isNewer("v1.1", "1.0.9"))
        assertTrue(AppVersion.isNewer("v2", "1.9.9"))
        assertTrue(AppVersion.isNewer("v1.10", "1.9"))
    }

    @Test fun sameOrLowerTagIsNotNewer() {
        assertFalse(AppVersion.isNewer("v1.0", "1.0"))
        assertFalse(AppVersion.isNewer("v1.0.0", "1.0"))
        assertFalse(AppVersion.isNewer("v1.0", "1.0.1"))
        assertFalse(AppVersion.isNewer("v0.9", "1.0"))
    }

    @Test fun unreadableVersionsAreNeverNewer() {
        assertFalse(AppVersion.isNewer("nightly", "1.0"))
        assertFalse(AppVersion.isNewer("v1.1", "unversioned"))
        assertFalse(AppVersion.isNewer("", ""))
    }

    @Test fun findsTagInDownloadAddress() {
        assertEquals("v1.0.1", AppVersion.tagFromDownloadAddress("https://github.com/TinkersNook/Wisian/releases/download/v1.0.1/Wisian.apk"))
        assertEquals("v2", AppVersion.tagFromDownloadAddress("https://github.com/a/b/releases/download/v2/Wisian.apk?x=1"))
        assertNull(AppVersion.tagFromDownloadAddress("https://github.com/TinkersNook/Wisian/releases"))
        assertNull(AppVersion.tagFromDownloadAddress("https://github.com/a/b/releases/download//Wisian.apk"))
    }

    @Test fun showsTagWithoutV() {
        assertEquals("1.0.1", AppVersion.display("v1.0.1"))
        assertEquals("1.0", AppVersion.display("1.0"))
    }
}
