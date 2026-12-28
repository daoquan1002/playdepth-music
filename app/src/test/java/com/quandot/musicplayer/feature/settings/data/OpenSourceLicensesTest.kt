/** OpenSourceLicensesTest — Unit tests for license paragraph splitting, URL span extraction, and caching. */
package com.quandot.musicplayer.feature.settings.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class OpenSourceLicensesTest {

    @Test
    fun parseLicenseParagraphs_handlesCrlfAndExtractsCleanUrlOffsets() {
        val sample = "Copyright Notice\r\n\r\nSee https://www.gnu.org/licenses/gpl-3.0.txt. Also http://example.org/foo, and https://ffmpeg.org/legal.html;\r\n\r\n   \r\n\r\nFinal paragraph."

        val paragraphs = OpenSourceLicenses.parseLicenseParagraphs(sample)

        assertEquals(3, paragraphs.size)
        assertEquals("Copyright Notice", paragraphs[0].text)
        assertTrue(paragraphs[0].links.isEmpty())

        val linkPara = paragraphs[1]
        assertEquals(3, linkPara.links.size)
        assertEquals("https://www.gnu.org/licenses/gpl-3.0.txt", linkPara.links[0].url)
        assertEquals("http://example.org/foo", linkPara.links[1].url)
        assertEquals("https://ffmpeg.org/legal.html", linkPara.links[2].url)
        linkPara.links.forEach { link ->
            assertEquals(link.url, linkPara.text.substring(link.start, link.end))
        }

        assertEquals("Final paragraph.", paragraphs[2].text)
    }

    @Test
    fun getCachedLicenseParagraphs_returnsImmediatelyForCreditsWithoutRawResource() {
        val lrclib = OpenSourceLicenses.credits.first { it.id == "lrclib" }

        val first = OpenSourceLicenses.getCachedLicenseParagraphs(lrclib)
        val second = OpenSourceLicenses.getCachedLicenseParagraphs(lrclib)

        assertNotNull(first)
        assertTrue(first!!.isNotEmpty())
        assertSame(first, second)
        assertTrue(first.any { para -> para.links.any { it.url == "https://lrclib.net" } })
    }

    @Test
    fun getCachedLicenseParagraphs_returnsNullBeforeRawResourceIsLoaded() {
        val customWithRaw = OpenSourceCredit(
            id = "uncached_test_credit",
            name = "Test",
            author = "Test",
            artifact = "test:artifact:1.0",
            licenseName = "Apache-2.0",
            url = "https://example.org",
            licenseText = "Header",
            licenseRawRes = android.R.string.ok,
        )

        assertNull(OpenSourceLicenses.getCachedLicenseParagraphs(customWithRaw))
        val headerOnly = OpenSourceLicenses.getHeaderLicenseParagraphs(customWithRaw)
        assertEquals(1, headerOnly.size)
        assertEquals("Header", headerOnly.first().text)
    }

    @Test
    fun credits_haveUniqueIdsNonBlankMetadataAndIncludeBundledRuntimeLibraries() {
        val credits = OpenSourceLicenses.credits
        val ids = credits.map { it.id }
        assertEquals(ids.distinct().size, ids.size)
        credits.forEach { credit ->
            assertTrue(credit.name.isNotBlank())
            assertTrue(credit.author.isNotBlank())
            assertTrue(credit.artifact.isNotBlank())
            assertTrue(credit.licenseName.isNotBlank())
            assertTrue(credit.url.startsWith("https://"))
            assertTrue(credit.licenseText.isNotBlank())
        }
        val expectedIds = setOf(
            "androidx_datastore_protobuf",
            "compose_multiplatform",
            "snakeyaml_engine_kmp",
            "urlencoder_lib",
            "jspecify",
            "hiddenapibypass",
        )
        assertTrue(ids.containsAll(expectedIds))
    }
}
