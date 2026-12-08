/**
 * BaselineProfileGenerator — Automated ART Baseline & Startup Profile collector for Release builds.
 *
 * @remarks
 * Executes cold startup (`includeInStartupProfile = true`) for DEX layout optimization and core
 * library/navigation journeys (`includeInStartupProfile = false`) on API 33+ via `pm dump-profiles`
 * and `ProfileInstallReceiver` broadcasts, avoiding `androidx.benchmark.Shell`'s `su root id` probe
 * which hangs on APatch-rooted devices and avoiding destructive `pm uninstall` app-data wipes.
 *
 * @see androidx.benchmark.macro.junit4.BaselineProfileRule
 */
package com.quandot.musicplayer.baselineprofile

// External SDK / Jetpack / third-party libraries
import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// ═══ Constants ═══
private const val TARGET_PACKAGE = "com.quandot.playdepth.music"
private const val TARGET_ACTIVITY = "com.quandot.musicplayer.MainActivity"
private const val PROFILE_INSTALL_RECEIVER =
    "$TARGET_PACKAGE/androidx.profileinstaller.ProfileInstallReceiver"
private const val PROFMAN_DUMP_DIR = "/data/misc/profman"
private const val FIND_TIMEOUT_MS = 500L
private const val IDLE_TIMEOUT_MS = 1_000L
private const val STARTUP_SETTLE_MS = 2_000L
private const val SAVE_PROFILE_SETTLE_MS = 1_500L
private const val COLLECT_ITERATIONS = 2

// ═══ Generator ═══
@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    private var permissionsGranted = false
    private var onboardingChecked = false

    @Test
    fun startup() {
        collectProfileDirect(
            testName = "startup",
            includeInStartupProfile = true,
        ) { device ->
            SystemClock.sleep(STARTUP_SETTLE_MS)
            dismissOnboardingOnce(device)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    @Test
    fun libraryAndNavigationJourneys() {
        collectProfileDirect(
            testName = "libraryAndNavigationJourneys",
            includeInStartupProfile = false,
        ) { device ->
            SystemClock.sleep(STARTUP_SETTLE_MS)
            dismissOnboardingOnce(device)
            device.waitForIdle(IDLE_TIMEOUT_MS)

            // Collapse Now Playing sheet if restored/expanded so library tabs are accessible
            val collapseBtn = device.findObject(By.desc("Thu nhỏ"))
                ?: device.findObject(By.desc("Collapse"))
                ?: device.findObject(By.desc("Minimize"))
            if (collapseBtn != null) {
                collapseBtn.click()
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }

            // Scroll vertical library list if scrollable content is present
            device.findObject(By.scrollable(true))?.let { scrollable ->
                scrollable.fling(Direction.DOWN)
                device.waitForIdle(IDLE_TIMEOUT_MS)
                scrollable.fling(Direction.UP)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }

            // Traverse primary library tabs (supports English & Vietnamese locales)
            val tabPrefixes = listOf(
                "Albums", "Album",
                "Artists", "Nghệ sĩ",
                "Playlists", "Danh sách phát",
                "Songs", "Bài hát",
            )
            for (prefix in tabPrefixes) {
                val tab = device.findObject(By.textStartsWith(prefix)) ?: continue
                tab.click()
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }

            // Open Settings screen and return cleanly to compile settings composables
            val settingsBtn = device.findObject(By.desc("Settings"))
                ?: device.findObject(By.desc("Cài đặt"))
            if (settingsBtn != null) {
                settingsBtn.click()
                device.waitForIdle(IDLE_TIMEOUT_MS)
                device.pressBack()
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        }
    }

    // ═══ Private Helpers ═══
    private fun collectProfileDirect(
        testName: String,
        includeInStartupProfile: Boolean,
        journey: (UiDevice) -> Unit,
    ) {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "Non-root direct ART profile capture requires Android 13 (API 33) or higher."
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        grantStoragePermissionsOnce()

        // Suppress background ProfileInstaller bootstrap during capture so ART collects live JIT paths
        execShell(
            "am broadcast -a androidx.profileinstaller.action.SKIP_FILE " +
                "-e EXTRA_SKIP_FILE_OPERATION WRITE_SKIP_FILE $PROFILE_INSTALL_RECEIVER",
        )

        try {
            val dryRun = InstrumentationRegistry.getArguments()
                .getString("androidx.benchmark.dryRunMode.enable") == "true"
            val iterations = if (dryRun) 1 else COLLECT_ITERATIONS
            repeat(iterations) {
                execShell("am force-stop $TARGET_PACKAGE")
                device.pressHome()
                execShell("am start -W -n $TARGET_PACKAGE/$TARGET_ACTIVITY")
                journey(device)
                execShell("am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE $PROFILE_INSTALL_RECEIVER")
                SystemClock.sleep(SAVE_PROFILE_SETTLE_MS)
                execShell("am force-stop $TARGET_PACKAGE")
            }

            val rawProfile = dumpAndReadProfileRules()
            val filteredProfile = rawProfile
                .lineSequence()
                .map(String::trim)
                .filter { line -> line.isNotEmpty() && !line.startsWith("[") && !line.contains("+") }
                .distinct()
                .sorted()
                .joinToString(separator = "\n")

            check(filteredProfile.isNotBlank()) {
                "Extracted ART profile for $TARGET_PACKAGE is empty after '$testName'."
            }

            writeAndReportProfileArtifact(
                testName = testName,
                includeInStartupProfile = includeInStartupProfile,
                profileContent = filteredProfile,
            )
        } finally {
            execShell(
                "am broadcast -a androidx.profileinstaller.action.SKIP_FILE " +
                    "-e EXTRA_SKIP_FILE_OPERATION DELETE_SKIP_FILE $PROFILE_INSTALL_RECEIVER",
            )
        }
    }

    private fun dumpAndReadProfileRules(): String {
        val profFileName = "$TARGET_PACKAGE-primary.prof.txt"
        execShell("pm dump-profiles --dump-classes-and-methods $TARGET_PACKAGE")

        val mediaDir = resolveUsableMediaDir()
        val stagedFile = File(mediaDir, "raw_$profFileName")
        stagedFile.delete()
        execShell("mv $PROFMAN_DUMP_DIR/$profFileName ${stagedFile.absolutePath}")
        check(stagedFile.exists()) {
            "Expected profman dump file at ${stagedFile.absolutePath} after pm dump-profiles."
        }
        return try {
            stagedFile.readText()
        } finally {
            stagedFile.delete()
        }
    }

    private fun writeAndReportProfileArtifact(
        testName: String,
        includeInStartupProfile: Boolean,
        profileContent: String,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val kindToken = if (includeInStartupProfile) "startup-prof" else "baseline-prof"
        val formatter = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val fileName = "BaselineProfileGenerator_$testName-$kindToken-${formatter.format(Date())}.txt"

        val mediaDir = resolveUsableMediaDir()
        val additionalDirArg = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val outputDir = additionalDirArg?.let(::File) ?: mediaDir
        outputDir.mkdirs()

        val mediaFile = File(mediaDir, fileName)
        mediaFile.writeText(profileContent)
        val finalFile = if (mediaDir.canonicalPath == outputDir.canonicalPath) {
            mediaFile
        } else {
            File(outputDir, fileName).also { dest ->
                mediaFile.copyTo(dest, overwrite = true)
                mediaFile.delete()
            }
        }

        val statusBundle = Bundle().apply {
            putString("additionalTestOutputFile_$fileName", finalFile.absolutePath)
        }
        instrumentation.sendStatus(2, statusBundle)
    }

    private fun resolveUsableMediaDir(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        return context.externalMediaDirs.firstOrNull { dir ->
            (dir != null) && (Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED)
        } ?: error("No mounted externalMediaDirs available for profile output.")
    }

    private fun grantStoragePermissionsOnce() {
        if (permissionsGranted) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            execShell("pm grant $TARGET_PACKAGE ${Manifest.permission.READ_MEDIA_AUDIO}")
            execShell("pm grant $TARGET_PACKAGE ${Manifest.permission.READ_MEDIA_IMAGES}")
        } else {
            execShell("pm grant $TARGET_PACKAGE ${Manifest.permission.READ_EXTERNAL_STORAGE}")
        }
        permissionsGranted = true
    }

    private fun dismissOnboardingOnce(device: UiDevice) {
        if (onboardingChecked) return
        val startButton = device.wait(
            Until.findObject(By.text(Pattern.compile("(?i)get started|start|bắt đầu|tiếp tục"))),
            FIND_TIMEOUT_MS,
        )
        if ((startButton != null) && startButton.isEnabled) {
            startButton.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
        onboardingChecked = true
    }

    private fun execShell(command: String): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        return ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand(command),
        ).bufferedReader().use { it.readText().trim() }
    }
}
