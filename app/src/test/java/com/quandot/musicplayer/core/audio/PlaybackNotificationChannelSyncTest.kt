/** PlaybackNotificationChannelSyncTest — Unit tests for notification channel sync policies and 21-locale coverage. */
package com.quandot.musicplayer.core.audio

import android.content.Intent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser

// ═══ Constants ═══
private const val CHANNEL_STRING_NAME = "notification_channel_now_playing"

// ═══ Unit Tests ═══
class PlaybackNotificationChannelSyncTest {

    @Test
    fun shouldUpdateNotificationChannelName_detectsMissingAndChangedNamesOnly() {
        assertTrue(shouldUpdateNotificationChannelName(existingName = null, targetName = "Now playing"))
        assertTrue(shouldUpdateNotificationChannelName(existingName = "", targetName = "Now playing"))
        assertTrue(shouldUpdateNotificationChannelName(existingName = "Đang phát", targetName = "Now playing"))
        assertFalse(shouldUpdateNotificationChannelName(existingName = "Đang phát", targetName = "Đang phát"))
        assertFalse(shouldUpdateNotificationChannelName(existingName = "Now playing", targetName = "Now playing"))
    }

    @Test
    fun shouldHandleLocaleBroadcast_filtersActionAndTargetPackage() {
        val selfPkg = "com.quandot.playdepth.music"
        assertTrue(
            shouldHandleLocaleBroadcast(
                action = Intent.ACTION_LOCALE_CHANGED,
                targetPackage = null,
                selfPackage = selfPkg,
            ),
        )
        assertTrue(
            shouldHandleLocaleBroadcast(
                action = Intent.ACTION_LOCALE_CHANGED,
                targetPackage = selfPkg,
                selfPackage = selfPkg,
            ),
        )
        assertFalse(
            shouldHandleLocaleBroadcast(
                action = Intent.ACTION_LOCALE_CHANGED,
                targetPackage = "com.other.app",
                selfPackage = selfPkg,
            ),
        )
        assertFalse(
            shouldHandleLocaleBroadcast(
                action = Intent.ACTION_VIEW,
                targetPackage = selfPkg,
                selfPackage = selfPkg,
            ),
        )
        assertFalse(
            shouldHandleLocaleBroadcast(
                action = null,
                targetPackage = null,
                selfPackage = selfPkg,
            ),
        )
    }

    @Test
    fun notificationChannelNowPlaying_isDefinedAndNonBlankForAllConfiguredLocales() {
        val resDir = resolveMainResDir()
        val configuredLocales = parseConfiguredLocales(File(resDir, "xml/locales_config.xml"))
        assertEquals(21, configuredLocales.size)

        val foundTranslations = linkedMapOf<String, String>()
        for (localeTag in configuredLocales) {
            val valuesDirName = localeTagToValuesDir(localeTag)
            val stringsFile = File(resDir, "$valuesDirName/strings.xml")
            assertTrue("Missing $valuesDirName/strings.xml", stringsFile.isFile)
            val value = parseStringResource(stringsFile, CHANNEL_STRING_NAME)
            assertNotNull("Missing $CHANNEL_STRING_NAME in $valuesDirName/strings.xml", value)
            assertTrue("Blank $CHANNEL_STRING_NAME in $valuesDirName/strings.xml", value!!.isNotBlank())
            foundTranslations[localeTag] = value
        }

        assertEquals("Now playing", foundTranslations["en"])
        assertEquals("Đang phát", foundTranslations["vi"])
    }

    // ═══ XML Test Helpers ═══
    private fun resolveMainResDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res"))
            .firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/res from working directory ${File(".").absolutePath}")

    private fun localeTagToValuesDir(tag: String): String = when (tag) {
        "en" -> "values"
        "id" -> "values-in"
        "zh-CN" -> "values-zh-rCN"
        "zh-TW" -> "values-zh-rTW"
        else -> "values-$tag"
    }

    private fun parseConfiguredLocales(file: File): List<String> {
        assertTrue("Missing locales_config.xml at ${file.path}", file.isFile)
        val result = mutableListOf<String>()
        file.inputStream().use { stream ->
            val parser = KXmlParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                setInput(stream, Charsets.UTF_8.name())
            }
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if ((event == XmlPullParser.START_TAG) && (parser.name == "locale")) {
                    parser.getAttributeValue(null, "android:name")
                        ?.takeIf { it.isNotBlank() }
                        ?.let(result::add)
                }
                event = parser.next()
            }
        }
        return result
    }

    private fun parseStringResource(file: File, targetName: String): String? {
        file.inputStream().use { stream ->
            val parser = KXmlParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                setInput(stream, Charsets.UTF_8.name())
            }
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if ((event == XmlPullParser.START_TAG) &&
                    (parser.name == "string") &&
                    (parser.getAttributeValue(null, "name") == targetName)
                ) {
                    return parser.nextText()
                }
                event = parser.next()
            }
        }
        return null
    }
}
