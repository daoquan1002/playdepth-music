/** BaselineProfileGenerator — Comprehensive ART Baseline & Startup Profile collector for PlayDepth Release builds. */
package com.quandot.musicplayer.baselineprofile

import android.Manifest
import android.graphics.Rect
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
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

// ═══ Constants ═══
private const val DEFAULT_TARGET_PACKAGE = "com.quandot.playdepth.music"
private const val TARGET_ACTIVITY = "com.quandot.musicplayer.MainActivity"
private const val PROFMAN_DUMP_DIR = "/data/misc/profman"

private const val FIND_TIMEOUT_MS = 1_200L
private const val SHORT_FIND_TIMEOUT_MS = 350L
private const val IDLE_TIMEOUT_MS = 500L
private const val STARTUP_SETTLE_MS = 1_800L
private const val STEP_SETTLE_MS = 400L
private const val PLAYBACK_SETTLE_MS = 1_100L
private const val SAVE_PROFILE_SETTLE_MS = 1_400L
private const val STARTUP_ITERATIONS = 2
private const val JOURNEY_ITERATIONS = 2
private const val MAX_SCROLL_SEARCH_STEPS = 5
private const val MAX_TAB_SCROLL_STEPS = 8
private const val TAB_DRAG_STEPS = 48
private const val TAB_FAST_RESET_STEPS = 18

private val DESC_SETTINGS = listOf("Cài đặt", "Settings")
private val DESC_EQUALIZER = listOf("Bộ chỉnh âm", "Equalizer")
private val DESC_SEARCH = listOf("Tìm kiếm", "Search")
private val DESC_CLEAR = listOf("Xóa", "Clear")
private val DESC_LAYOUT = listOf("Chuyển chế độ hiển thị", "Switch layout")
private val DESC_SORT = listOf("Sắp xếp", "Sort")
private val DESC_MORE = listOf("Tùy chọn", "More options")
private val DESC_PLAY_ALL = listOf("Phát tất cả", "Play all")
private val DESC_COLLAPSE = listOf("Thu nhỏ", "Collapse", "Minimize")
private val DESC_PLAY = listOf("Phát", "Play")
private val DESC_PAUSE = listOf("Tạm dừng", "Pause")
private val DESC_NEXT = listOf("Bài tiếp theo", "Next track")
private val DESC_PREVIOUS = listOf("Bài trước", "Previous track")
private val DESC_SHUFFLE = listOf("Trộn bài", "Shuffle")
private val DESC_REPEAT = listOf("Lặp bài", "Repeat")
private val DESC_LYRICS = listOf("Lời bài hát", "Lyrics")
private val DESC_QUEUE = listOf("Hàng đợi", "Queue")
private val DESC_SLEEP_TIMER = listOf("Hẹn giờ tắt nhạc", "Sleep timer")
private val DESC_BACK = listOf("Quay lại", "Back")

private val TAB_SONGS_LABELS = listOf("Bài hát", "Songs")
private val TAB_ALBUMS_LABELS = listOf("Album", "Albums")
private val TAB_ARTISTS_LABELS = listOf("Nghệ sĩ", "Artists")
private val TAB_GENRES_LABELS = listOf("Thể loại", "Genres")
private val TAB_YEARS_LABELS = listOf("Năm", "Years")
private val TAB_FOLDERS_LABELS = listOf("Thư mục", "Folders")
private val TAB_FILES_LABELS = listOf("Tệp", "Files")
private val TAB_PLAYLISTS_LABELS = listOf("Danh sách phát", "Playlists")
private val FILES_ROOT_LABELS = listOf("Trên thiết bị này", "On this device")
private val FILES_VOLUME_LABELS = listOf(
    "Bộ nhớ trong",
    "Internal storage",
    "Thẻ nhớ",
    "SD card",
    "SD Card",
    "USB OTG",
)
private val PLAYLIST_SYSTEM_LABELS = listOf(
    "Bài hát yêu thích",
    "Favorite songs",
    "Lịch sử nghe",
    "Listening history",
    "Yêu thích",
    "Favorites",
    "Lịch sử",
    "History",
)

private val ALL_TAB_PATTERN: Pattern = Pattern.compile(
    "^(?:Bài hát|Songs|Album|Albums|Nghệ sĩ|Artists|Thể loại|Genres|Năm|Years|" +
        "Thư mục|Folders|Tệp|Files|Danh sách phát|Playlists)(?:\\s*\\(\\d+\\))?$",
)

// ═══ Generator ═══
@RunWith(AndroidJUnit4::class)
@LargeTest
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    private val targetPackage: String
        get() = InstrumentationRegistry.getArguments()
            .getString("targetAppId")
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_TARGET_PACKAGE

    private val profileInstallReceiver: String
        get() = "$targetPackage/androidx.profileinstaller.ProfileInstallReceiver"

    @Test
    fun step01_startup() {
        val device = prepareTargetAppForStartupProfile()
        execShell("pm compile --reset $targetPackage")
        collectProfileDirect(
            testName = "startup",
            includeInStartupProfile = true,
            iterations = STARTUP_ITERATIONS,
            device = device,
        ) { uiDevice ->
            waitForLibraryReady(uiDevice)
            SystemClock.sleep(STARTUP_SETTLE_MS)
            uiDevice.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    @Test
    fun step02_libraryTabsSearchSortAndLayout() {
        collectProfileDirect(
            testName = "libraryTabsSearchSortAndLayout",
            includeInStartupProfile = false,
            iterations = JOURNEY_ITERATIONS,
        ) { device ->
            waitForLibraryReady(device)
            collapseNowPlayingIfOpen(device)
            check(selectLibraryTab(device, TAB_SONGS_LABELS, scrollToStart = true)) {
                "Failed to select initial Songs tab."
            }

            flingScreenDown(device)
            flingScreenUp(device)

            exerciseSortMenu(device)
            exerciseGridLayoutToggle(device)

            val secondaryTabs = listOf(
                TAB_ALBUMS_LABELS,
                TAB_ARTISTS_LABELS,
                TAB_GENRES_LABELS,
                TAB_YEARS_LABELS,
                TAB_FOLDERS_LABELS,
                TAB_FILES_LABELS,
                TAB_PLAYLISTS_LABELS,
            )
            for (tabLabels in secondaryTabs) {
                check(selectLibraryTab(device, tabLabels, scrollToStart = false)) {
                    "Failed to select library tab '${tabLabels.first()}'."
                }
                flingScreenDown(device)
                flingScreenUp(device)
                if (tabLabels === TAB_PLAYLISTS_LABELS) {
                    exerciseCreatePlaylistDialog(device)
                } else if (tabLabels === TAB_FILES_LABELS) {
                    exerciseFilesVolumeDrillIn(device)
                } else if (
                    tabLabels === TAB_ALBUMS_LABELS ||
                    tabLabels === TAB_ARTISTS_LABELS ||
                    tabLabels === TAB_GENRES_LABELS
                ) {
                    exerciseSortMenuPreviewOnly(device)
                }
            }

            check(selectLibraryTab(device, TAB_SONGS_LABELS, scrollToStart = true)) {
                "Failed to return to Songs tab before library search."
            }
            exerciseLibrarySearch(device)
        }
    }

    @Test
    fun step03_libraryDetailsAndSongDialogs() {
        collectProfileDirect(
            testName = "libraryDetailsAndSongDialogs",
            includeInStartupProfile = false,
            iterations = JOURNEY_ITERATIONS,
        ) { device ->
            waitForLibraryReady(device)
            collapseNowPlayingIfOpen(device)
            check(selectLibraryTab(device, TAB_SONGS_LABELS, scrollToStart = true)) {
                "Failed to select initial Songs tab."
            }

            exerciseSongActionSheetAndInfo(device)

            val detailTabs = listOf(
                TAB_ALBUMS_LABELS,
                TAB_ARTISTS_LABELS,
                TAB_GENRES_LABELS,
                TAB_YEARS_LABELS,
                TAB_FOLDERS_LABELS,
                TAB_PLAYLISTS_LABELS,
            )
            for (tabLabels in detailTabs) {
                check(selectLibraryTab(device, tabLabels, scrollToStart = false)) {
                    "Failed to select detail tab '${tabLabels.first()}'."
                }
                val isPlaylistTab = tabLabels === TAB_PLAYLISTS_LABELS
                waitForLibraryTabContentReady(device, isPlaylistTab)
                val expectDetail = isPlaylistTab || hasClickableContentItem(device, minYRatio = 0.24f)
                val opened = if (isPlaylistTab) {
                    openFirstPlaylistDetailItem(device)
                } else {
                    openFirstLibraryDetailItem(device)
                }
                if (expectDetail) {
                    check(opened) {
                        "Failed to open detail screen from tab '${tabLabels.first()}'."
                    }
                }
                if (!opened) continue
                SystemClock.sleep(STEP_SETTLE_MS)
                flingScreenDown(device)
                flingScreenUp(device)
                navigateBackToLibrary(device)
            }

            selectLibraryTab(device, TAB_SONGS_LABELS, scrollToStart = true)
        }
    }

    @Test
    fun step04_playbackNowPlayingLyricsQueue() {
        collectProfileDirect(
            testName = "playbackNowPlayingLyricsQueue",
            includeInStartupProfile = false,
            iterations = JOURNEY_ITERATIONS,
        ) { device ->
            waitForLibraryReady(device)
            collapseNowPlayingIfOpen(device)
            selectLibraryTab(device, TAB_SONGS_LABELS, scrollToStart = true)

            startPlaybackFromLibrary(device)
            SystemClock.sleep(PLAYBACK_SETTLE_MS)

            findByAnyDesc(device, DESC_NEXT, SHORT_FIND_TIMEOUT_MS)?.let { nextBtn ->
                safeClick(nextBtn)
                SystemClock.sleep(650L)
            }

            if (openNowPlayingFromMiniPlayer(device)) {
                SystemClock.sleep(PLAYBACK_SETTLE_MS)
                exerciseNowPlayingTransport(device)
                exerciseNowPlayingSeekbar(device)
                exerciseNowPlayingLyrics(device)
                exerciseNowPlayingQueue(device)
                exerciseSleepTimerDialog(device)
                exerciseNowPlayingMoreMenu(device)
                pausePlaybackIfPlaying(device)
                collapseNowPlayingIfOpen(device)
            } else {
                pausePlaybackIfPlaying(device)
            }
        }
    }

    @Test
    fun step05_audiophileDspAllModules() {
        collectProfileDirect(
            testName = "audiophileDspAllModules",
            includeInStartupProfile = false,
            iterations = JOURNEY_ITERATIONS,
        ) { device ->
            waitForLibraryReady(device)
            collapseNowPlayingIfOpen(device)

            val eqBtn = findByAnyDesc(device, DESC_EQUALIZER, FIND_TIMEOUT_MS) ?: return@collectProfileDirect
            if (!safeClick(eqBtn)) return@collectProfileDirect
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(STEP_SETTLE_MS)

            val switchedDevice = selectHeadphonesDspProfile(device)
            val toggledMaster = ensureDspMasterEnabled(device)

            val dspModules = listOf(
                listOf("Graphic EQ"),
                listOf("Parametric EQ"),
                listOf("Headphone Crossfeed"),
                listOf("Âm thanh vòm", "Surround Virtualizer"),
                listOf("Bộ nén động", "Compressor"),
                listOf("Cân bằng, Stereo", "Balance, Stereo"),
            )
            for (labels in dspModules) {
                if (!clickByAnyTextScrollable(device, labels)) continue
                SystemClock.sleep(500L)
                scrollScreenDown(device)
                scrollScreenUp(device)
                if (labels.first() == "Graphic EQ" || labels.first() == "Parametric EQ") {
                    exerciseEqPresetsDialog(device)
                }
                navigateBackOneLevel(device)
            }

            scrollScreenUp(device)
            scrollScreenUp(device)
            if (toggledMaster) {
                toggleDspMasterSwitch(device)
                SystemClock.sleep(STEP_SETTLE_MS)
            }
            if (switchedDevice) {
                findOnScreenByTextStartsWithAny(device, listOf("Về ", "Use "), SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
            navigateBackToLibrary(device)
        }
    }

    @Test
    fun step06_settingsAllPagesAndAbout() {
        collectProfileDirect(
            testName = "settingsAllPagesAndAbout",
            includeInStartupProfile = false,
            iterations = JOURNEY_ITERATIONS,
        ) { device ->
            waitForLibraryReady(device)
            collapseNowPlayingIfOpen(device)

            if (!ensureOnSettingsRoot(device)) return@collectProfileDirect

            exerciseSettingsCategoryWithNested(
                device = device,
                categoryLabels = listOf("Giao diện", "Appearance"),
                nestedPages = listOf(listOf("Hình nền ứng dụng", "App wallpaper")),
            )
            exerciseSettingsCategoryWithNested(
                device = device,
                categoryLabels = listOf("Tùy chọn phát", "Playback options"),
                nestedPages = emptyList(),
            )
            exerciseAudioSettingsCategory(device)
            exerciseSettingsCategoryWithNested(
                device = device,
                categoryLabels = listOf("Lời bài hát", "Lyrics"),
                nestedPages = listOf(
                    listOf("Nhà cung cấp dịch", "Translation providers"),
                    listOf("Nguồn cung cấp lời bài hát", "Lyrics providers"),
                ),
            )
            exerciseLibrarySettingsCategory(device)
            exerciseSettingsCategoryWithNested(
                device = device,
                categoryLabels = listOf("Gỡ lỗi", "Debugging"),
                nestedPages = emptyList(),
            )
            exerciseSettingsCategoryWithNested(
                device = device,
                categoryLabels = listOf("Sao lưu và khôi phục", "Backup & Restore"),
                nestedPages = emptyList(),
            )
            exerciseAboutAndLicenses(device)

            navigateBackToLibrary(device)
        }
    }

    // ═══ Onboarding & Startup Preparation ═══
    private fun prepareTargetAppForStartupProfile(): UiDevice {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        grantRuntimePermissions()

        execShell("am force-stop $targetPackage")
        device.pressHome()
        execShell("am start -W -n $targetPackage/$TARGET_ACTIVITY")
        SystemClock.sleep(STARTUP_SETTLE_MS)
        completeOnboardingIfVisible(device)
        waitForLibraryReady(device)
        collapseNowPlayingIfOpen(device)
        execShell("am force-stop $targetPackage")
        return device
    }

    private fun grantRuntimePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            execShell("pm grant $targetPackage ${Manifest.permission.BLUETOOTH_CONNECT}")
            execShell("pm grant $targetPackage ${Manifest.permission.BLUETOOTH_SCAN}")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            execShell("pm grant $targetPackage ${Manifest.permission.READ_MEDIA_AUDIO}")
            execShell("pm grant $targetPackage ${Manifest.permission.READ_MEDIA_IMAGES}")
            execShell("pm grant $targetPackage ${Manifest.permission.POST_NOTIFICATIONS}")
        } else {
            execShell("pm grant $targetPackage ${Manifest.permission.READ_EXTERNAL_STORAGE}")
        }
    }

    private fun completeOnboardingIfVisible(device: UiDevice) {
        if (findByAnyDesc(device, DESC_SETTINGS, SHORT_FIND_TIMEOUT_MS) != null) return
        val startPattern = Pattern.compile("(?i)^(get started|bắt đầu)$")
        repeat(2) {
            if (findByAnyDesc(device, DESC_SETTINGS, SHORT_FIND_TIMEOUT_MS) != null) return
            val selectedDefault = clickByAnyTextScrollable(device, listOf("Mặc định", "Default")) ||
                clickByAnyTextScrollable(device, listOf("Quét qua MediaStore", "Uses MediaStore"))
            if (selectedDefault) {
                device.waitForIdle(IDLE_TIMEOUT_MS)
                SystemClock.sleep(STEP_SETTLE_MS)
            }
            val startBtn = device.wait(Until.findObject(By.text(startPattern)), FIND_TIMEOUT_MS)
            if (startBtn != null) {
                safeClick(startBtn)
                device.waitForIdle(IDLE_TIMEOUT_MS)
                SystemClock.sleep(STARTUP_SETTLE_MS)
            }
            if (findByAnyDesc(device, DESC_SETTINGS, FIND_TIMEOUT_MS * 2) != null) return
        }
    }

    private fun waitForLibraryReady(device: UiDevice) {
        device.wait(Until.hasObject(By.pkg(targetPackage)), FIND_TIMEOUT_MS * 2)
        if (findByAnyDesc(device, DESC_SETTINGS, FIND_TIMEOUT_MS) == null) {
            completeOnboardingIfVisible(device)
        }
        check(findByAnyDesc(device, DESC_SETTINGS, FIND_TIMEOUT_MS * 3) != null) {
            "MainActivity library screen did not load after onboarding bypass."
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    // ═══ Library Journey Helpers ═══
    private fun exerciseSortMenu(device: UiDevice) {
        val sortBtn = findByAnyDesc(device, DESC_SORT, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(sortBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        val altOption = findByAnyText(device, listOf("Nghệ sĩ", "Artist", "Tên Z-A", "Title Z-A"), SHORT_FIND_TIMEOUT_MS)
        if ((altOption != null) && safeClick(altOption)) {
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(STEP_SETTLE_MS)
            findByAnyDesc(device, DESC_SORT, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
            device.waitForIdle(IDLE_TIMEOUT_MS)
            findByAnyText(device, listOf("Tên A-Z", "Title A-Z"), SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        } else {
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    private fun exerciseSortMenuPreviewOnly(device: UiDevice) {
        val sortBtn = findByAnyDesc(device, DESC_SORT, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(sortBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        device.pressBack()
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    private fun exerciseGridLayoutToggle(device: UiDevice) {
        val toggleBtn = findByAnyDesc(device, DESC_LAYOUT, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(toggleBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        flingScreenDown(device)
        flingScreenUp(device)
        findByAnyDesc(device, DESC_LAYOUT, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    private fun exerciseLibrarySearch(device: UiDevice) {
        val searchBtn = findByAnyDesc(device, DESC_SEARCH, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(searchBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)

        device.findObject(By.focused(true))?.let { field ->
            runCatching { field.text = "a" }
            SystemClock.sleep(450L)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
        findByAnyDesc(device, DESC_CLEAR, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
        device.waitForIdle(IDLE_TIMEOUT_MS)

        val closedViaBtn = findByAnyDesc(device, DESC_BACK, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick) == true
        if (!closedViaBtn) {
            device.pressBack()
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        if ((device.currentPackageName == targetPackage) &&
            (findByAnyDesc(device, DESC_SETTINGS, FIND_TIMEOUT_MS) == null)
        ) {
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    private fun exerciseCreatePlaylistDialog(device: UiDevice) {
        val createBtn = findByAnyText(
            device,
            listOf("Tạo danh sách phát mới", "Create new playlist"),
            SHORT_FIND_TIMEOUT_MS,
        ) ?: findByAnyDesc(
            device,
            listOf("Tạo danh sách phát mới", "Create new playlist"),
            SHORT_FIND_TIMEOUT_MS,
        ) ?: return
        if (!safeClick(createBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        device.pressBack()
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    private fun exerciseFilesVolumeDrillIn(device: UiDevice) {
        val volumeTarget = findOnScreenByTextStartsWithAny(
            device,
            FILES_VOLUME_LABELS,
            FIND_TIMEOUT_MS,
        )
        val enteredVolume = if (volumeTarget != null) {
            safeClick(volumeTarget)
        } else {
            clickFirstContentItem(device, minYRatio = 0.22f)
        }
        if (!enteredVolume) return
        if (!waitForFilesBreadcrumbBar(device)) return

        scrollScreenDown(device)
        scrollScreenUp(device)

        if (clickFirstFilesDirectoryCard(device)) {
            SystemClock.sleep(STEP_SETTLE_MS)
            scrollScreenDown(device)
            scrollScreenUp(device)
            exerciseSortMenuPreviewOnly(device)
            if (clickFirstFilesDirectoryCard(device)) {
                SystemClock.sleep(STEP_SETTLE_MS)
                scrollScreenDown(device)
                scrollScreenUp(device)
            }
        }

        exitFilesBrowserToRoot(device)
    }

    private fun waitForFilesBreadcrumbBar(device: UiDevice): Boolean {
        val deadline = SystemClock.uptimeMillis() + FIND_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (findFilesBreadcrumbBackButton(device) != null) return true
            SystemClock.sleep(70L)
        }
        return false
    }

    private fun findFilesBreadcrumbBackButton(device: UiDevice): UiObject2? {
        val minY = (device.displayHeight * 0.14f).toInt()
        val maxY = (device.displayHeight * 0.34f).toInt()
        val maxX = (device.displayWidth * 0.28f).toInt()
        return DESC_BACK.flatMap { desc -> device.findObjects(By.desc(desc)) }
            .firstOrNull { obj ->
                val b = safeVisibleBounds(obj) ?: return@firstOrNull false
                (b.left >= 0) && (b.left < maxX) && (b.top in minY..maxY) && (b.width() > 0) && (b.height() > 0)
            }
    }

    private fun clickFirstFilesDirectoryCard(device: UiDevice): Boolean {
        val breadcrumbTopLimit = findFilesBreadcrumbBackButton(device)
            ?.let { safeVisibleBounds(it)?.bottom?.plus(12) }
            ?: (device.displayHeight * 0.26f).toInt()
        val maxY = (device.displayHeight * 0.80f).toInt()
        val minWidth = (device.displayWidth * 0.45f).toInt()
        val maxCenterX = (device.displayWidth * 0.80f).toInt()
        val card = device.findObjects(By.clickable(true))
            .firstOrNull { obj ->
                val b = safeVisibleBounds(obj) ?: return@firstOrNull false
                (b.top >= breadcrumbTopLimit) &&
                    (b.bottom <= maxY) &&
                    (b.width() >= minWidth) &&
                    (b.height() >= 80) &&
                    (b.centerX() < maxCenterX) &&
                    !hasDescendantWithAnyDesc(obj, DESC_MORE)
            } ?: return false
        if (!safeClick(card)) return false
        device.waitForIdle(IDLE_TIMEOUT_MS)
        return true
    }

    private fun hasDescendantWithAnyDesc(container: UiObject2, descriptions: List<String>): Boolean =
        descriptions.any { desc ->
            runCatching { container.findObject(By.desc(desc)) != null }.getOrDefault(false)
        }

    private fun exitFilesBrowserToRoot(device: UiDevice) {
        repeat(5) {
            if (findOnScreenByTextStartsWithAny(device, FILES_ROOT_LABELS, SHORT_FIND_TIMEOUT_MS) != null) return
            val backBtn = findFilesBreadcrumbBackButton(device)
            val acted = if (backBtn != null) safeClick(backBtn) else false
            if (!acted) {
                device.pressBack()
            }
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(STEP_SETTLE_MS)
        }
    }

    private fun exerciseSongActionSheetAndInfo(device: UiDevice) {
        val moreBtn = findByAnyDesc(device, DESC_MORE, FIND_TIMEOUT_MS) ?: return
        if (!safeClick(moreBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)

        val infoAction = findByAnyText(
            device,
            listOf("Chi tiết bài hát", "Song details", "Thông tin bài hát"),
            FIND_TIMEOUT_MS,
        )
        if ((infoAction != null) && safeClick(infoAction)) {
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(450L)
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
        if (findByAnyDesc(device, DESC_SETTINGS, SHORT_FIND_TIMEOUT_MS) == null) {
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    private fun selectLibraryTab(
        device: UiDevice,
        labels: List<String>,
        scrollToStart: Boolean,
    ): Boolean {
        val pattern = Pattern.compile(
            "^(?:${labels.joinToString("|") { Pattern.quote(it) }})(?:\\s*\\(\\d+\\))?$",
        )
        if (scrollToStart) {
            repeat(3) {
                swipeTabStrip(device, swipeLeft = false, fast = true)
            }
        }
        if (clickVisibleTab(device, pattern)) return true

        val primarySwipeLeft = !scrollToStart
        repeat(MAX_TAB_SCROLL_STEPS) {
            swipeTabStrip(device, swipeLeft = primarySwipeLeft, fast = false)
            if (clickVisibleTab(device, pattern)) return true
        }

        if (!scrollToStart) {
            repeat(4) {
                swipeTabStrip(device, swipeLeft = false, fast = true)
            }
            if (clickVisibleTab(device, pattern)) return true
            repeat(MAX_TAB_SCROLL_STEPS + 2) {
                swipeTabStrip(device, swipeLeft = true, fast = false)
                if (clickVisibleTab(device, pattern)) return true
            }
        }
        return false
    }

    private fun clickVisibleTab(device: UiDevice, pattern: Pattern): Boolean {
        val tab = findSafeTabObject(device, pattern) ?: return false
        val clickTarget = runCatching { tab.parent?.takeIf { it.isClickable } }.getOrNull() ?: tab
        if (!safeClick(clickTarget)) return false
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        return true
    }

    private fun swipeTabStrip(device: UiDevice, swipeLeft: Boolean, fast: Boolean) {
        val tabY = resolveTabStripY(device)
        val startX = when {
            fast && swipeLeft -> (device.displayWidth * 0.85f).toInt()
            fast -> (device.displayWidth * 0.18f).toInt()
            swipeLeft -> (device.displayWidth * 0.72f).toInt()
            else -> (device.displayWidth * 0.28f).toInt()
        }
        val endX = when {
            fast && swipeLeft -> (device.displayWidth * 0.18f).toInt()
            fast -> (device.displayWidth * 0.85f).toInt()
            swipeLeft -> (device.displayWidth * 0.36f).toInt()
            else -> (device.displayWidth * 0.64f).toInt()
        }
        val steps = if (fast) TAB_FAST_RESET_STEPS else TAB_DRAG_STEPS
        device.swipe(startX, tabY, endX, tabY, steps)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(200L)
    }

    private fun resolveTabStripY(device: UiDevice): Int {
        val maxY = (device.displayHeight * 0.28f).toInt()
        val visibleTab = device.findObjects(By.text(ALL_TAB_PATTERN))
            .mapNotNull(::safeVisibleBounds)
            .firstOrNull { b -> (b.top > 0) && (b.bottom < maxY) && (b.height() > 10) }
        return visibleTab?.centerY() ?: (device.displayHeight * 0.14f).toInt()
    }

    private fun findSafeTabObject(device: UiDevice, pattern: Pattern): UiObject2? {
        val maxY = (device.displayHeight * 0.28f).toInt()
        val minCenterX = (device.displayWidth * 0.06f).toInt()
        val maxCenterX = (device.displayWidth * 0.94f).toInt()
        return device.findObjects(By.text(pattern))
            .firstOrNull { obj ->
                val b = safeVisibleBounds(obj) ?: return@firstOrNull false
                (b.top > 0) &&
                    (b.bottom < maxY) &&
                    (b.width() >= 24) &&
                    (b.centerX() in minCenterX..maxCenterX)
            }
    }

    private fun waitForLibraryTabContentReady(device: UiDevice, isPlaylistTab: Boolean) {
        val deadline = SystemClock.uptimeMillis() + FIND_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val ready = if (isPlaylistTab) {
                findOnScreenByTextStartsWithAny(device, PLAYLIST_SYSTEM_LABELS, 70L) != null ||
                    hasClickableContentItem(device, minYRatio = 0.24f)
            } else {
                hasClickableContentItem(device, minYRatio = 0.24f)
            }
            if (ready) return
            SystemClock.sleep(70L)
        }
    }

    private fun openFirstLibraryDetailItem(device: UiDevice): Boolean {
        if (clickFirstContentItem(device, minYRatio = 0.24f)) {
            SystemClock.sleep(STEP_SETTLE_MS)
            if (isOnLibraryDetailScreen(device)) return true
        }
        val fallbackYs = listOf(0.28f, 0.34f, 0.42f)
        val tapX = (device.displayWidth * 0.28f).toInt()
        for (ratioY in fallbackYs) {
            device.click(tapX, (device.displayHeight * ratioY).toInt())
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(STEP_SETTLE_MS)
            if (isOnLibraryDetailScreen(device)) return true
        }
        return false
    }

    private fun openFirstPlaylistDetailItem(device: UiDevice): Boolean {
        val systemPlaylist = findOnScreenByTextStartsWithAny(
            device,
            PLAYLIST_SYSTEM_LABELS,
            FIND_TIMEOUT_MS,
        )
        if (systemPlaylist != null) {
            val clickTarget = runCatching { systemPlaylist.parent?.takeIf { it.isClickable } }.getOrNull()
                ?: systemPlaylist
            if (safeClick(clickTarget)) {
                device.waitForIdle(IDLE_TIMEOUT_MS)
                SystemClock.sleep(STEP_SETTLE_MS)
                if (isOnLibraryDetailScreen(device)) return true
            }
        }
        return openFirstLibraryDetailItem(device)
    }

    private fun isOnLibraryDetailScreen(device: UiDevice): Boolean =
        findTopLeftBackButton(device) != null

    private fun hasClickableContentItem(device: UiDevice, minYRatio: Float = 0.20f): Boolean =
        findFirstClickableContentItem(device, minYRatio) != null

    private fun clickFirstContentItem(device: UiDevice, minYRatio: Float = 0.20f): Boolean {
        val candidate = findFirstClickableContentItem(device, minYRatio) ?: return false
        if (!safeClick(candidate)) return false
        device.waitForIdle(IDLE_TIMEOUT_MS)
        return true
    }

    private fun findFirstClickableContentItem(device: UiDevice, minYRatio: Float): UiObject2? {
        val minY = (device.displayHeight * minYRatio).toInt()
        val maxY = (device.displayHeight * 0.78f).toInt()
        val minWidth = (device.displayWidth * 0.32f).toInt()
        val maxCenterX = (device.displayWidth * 0.80f).toInt()
        return device.findObjects(By.clickable(true))
            .firstOrNull { obj ->
                val b = safeVisibleBounds(obj) ?: return@firstOrNull false
                (b.top >= minY) &&
                    (b.bottom <= maxY) &&
                    (b.width() >= minWidth) &&
                    (b.height() >= 80) &&
                    (b.centerX() < maxCenterX)
            }
    }

    // ═══ Playback & Now Playing Helpers ═══
    private fun startPlaybackFromLibrary(device: UiDevice) {
        val playAll = findByAnyDesc(device, DESC_PLAY_ALL, SHORT_FIND_TIMEOUT_MS)
            ?: findByAnyText(device, DESC_PLAY_ALL, SHORT_FIND_TIMEOUT_MS)
        if ((playAll != null) && safeClick(playAll)) {
            device.waitForIdle(IDLE_TIMEOUT_MS)
            return
        }
        clickFirstContentItem(device)
    }

    private fun openNowPlayingFromMiniPlayer(device: UiDevice): Boolean {
        if (findByAnyDesc(device, DESC_COLLAPSE, SHORT_FIND_TIMEOUT_MS) != null) return true
        val minY = (device.displayHeight * 0.72f).toInt()
        val transportBounds = (DESC_PAUSE + DESC_PLAY + DESC_NEXT)
            .asSequence()
            .flatMap { desc -> device.findObjects(By.desc(desc)).asSequence() }
            .mapNotNull(::safeVisibleBounds)
            .firstOrNull { b -> b.top >= minY }
            ?: return false
        val tapX = (device.displayWidth * 0.28f).toInt()
        val tapY = transportBounds.centerY()
        device.click(tapX, tapY)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        return findByAnyDesc(device, DESC_COLLAPSE, FIND_TIMEOUT_MS) != null
    }

    private fun exerciseNowPlayingTransport(device: UiDevice) {
        findByAnyDesc(device, DESC_NEXT, SHORT_FIND_TIMEOUT_MS)?.let {
            safeClick(it)
            SystemClock.sleep(550L)
        }
        findByAnyDesc(device, DESC_PREVIOUS, SHORT_FIND_TIMEOUT_MS)?.let {
            safeClick(it)
            SystemClock.sleep(550L)
        }
        findByAnyDesc(device, DESC_PAUSE, SHORT_FIND_TIMEOUT_MS)?.let {
            safeClick(it)
            SystemClock.sleep(300L)
        }
        findByAnyDesc(device, DESC_PLAY, SHORT_FIND_TIMEOUT_MS)?.let {
            safeClick(it)
            SystemClock.sleep(400L)
        }
        repeat(2) {
            findByAnyDesc(device, DESC_SHUFFLE, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
            SystemClock.sleep(180L)
        }
        repeat(3) {
            findByAnyDesc(device, DESC_REPEAT, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
            SystemClock.sleep(180L)
        }
    }

    private fun exerciseNowPlayingSeekbar(device: UiDevice) {
        val playOrPause = findByAnyDesc(device, DESC_PAUSE + DESC_PLAY, SHORT_FIND_TIMEOUT_MS) ?: return
        val bounds = safeVisibleBounds(playOrPause) ?: return
        val seekY = (bounds.top - (device.displayHeight * 0.055f)).toInt()
            .coerceIn(100, device.displayHeight - 100)
        val x1 = (device.displayWidth * 0.28f).toInt()
        val x2 = (device.displayWidth * 0.52f).toInt()
        device.drag(x1, seekY, x2, seekY, 14)
        SystemClock.sleep(350L)
    }

    private fun exerciseNowPlayingLyrics(device: UiDevice) {
        val lyricsBtn = findByAnyDesc(device, DESC_LYRICS, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(lyricsBtn)) return
        SystemClock.sleep(850L)
        scrollCenterZone(device, down = true)
        findByAnyDesc(device, DESC_LYRICS, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
    }

    private fun exerciseNowPlayingQueue(device: UiDevice) {
        val queueBtn = findByAnyDesc(device, DESC_QUEUE, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(queueBtn)) return
        SystemClock.sleep(550L)
        scrollCenterZone(device, down = true)
        scrollCenterZone(device, down = false)
        findByAnyDesc(device, DESC_QUEUE, SHORT_FIND_TIMEOUT_MS)?.let(::safeClick)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
    }

    private fun exerciseSleepTimerDialog(device: UiDevice) {
        val sleepBtn = findByAnyDesc(device, DESC_SLEEP_TIMER, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(sleepBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(400L)
        device.pressBack()
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    private fun exerciseNowPlayingMoreMenu(device: UiDevice) {
        val moreBtn = findByAnyDesc(device, DESC_MORE, SHORT_FIND_TIMEOUT_MS) ?: return
        if (!safeClick(moreBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        findByAnyText(device, listOf("Chi tiết bài hát", "Song details"), SHORT_FIND_TIMEOUT_MS)?.let { info ->
            if (safeClick(info)) {
                device.waitForIdle(IDLE_TIMEOUT_MS)
                SystemClock.sleep(400L)
                device.pressBack()
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        }
        if (findByAnyDesc(device, DESC_COLLAPSE, SHORT_FIND_TIMEOUT_MS) == null) {
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    private fun pausePlaybackIfPlaying(device: UiDevice) {
        findByAnyDesc(device, DESC_PAUSE, SHORT_FIND_TIMEOUT_MS)?.let { pauseBtn ->
            safeClick(pauseBtn)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    private fun collapseNowPlayingIfOpen(device: UiDevice) {
        val collapseBtn = findByAnyDesc(device, DESC_COLLAPSE, SHORT_FIND_TIMEOUT_MS) ?: return
        safeClick(collapseBtn)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
    }

    // ═══ DSP Journey Helpers ═══
    private fun ensureDspMasterEnabled(device: UiDevice): Boolean {
        val masterSwitch = device.findObject(By.checkable(true))
        if ((masterSwitch != null) && safeIsChecked(masterSwitch)) return false
        val target = masterSwitch
            ?: findByAnyText(device, listOf("Bật bộ chỉnh âm", "Enable Equalizer"), FIND_TIMEOUT_MS)
            ?: return false
        if (!safeClick(target)) return false
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        return true
    }

    private fun toggleDspMasterSwitch(device: UiDevice) {
        val target = device.findObject(By.checkable(true))
            ?: findByAnyText(device, listOf("Bật bộ chỉnh âm", "Enable Equalizer"), SHORT_FIND_TIMEOUT_MS)
            ?: return
        safeClick(target)
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    private fun selectHeadphonesDspProfile(device: UiDevice): Boolean {
        val maxY = (device.displayHeight * 0.22f).toInt()
        val badgeLabels = listOf("Loa", "Speaker", "Bluetooth", "USB DAC")
        val badge = badgeLabels.firstNotNullOfOrNull { label ->
            device.findObjects(By.text(label)).firstOrNull { obj ->
                val b = safeVisibleBounds(obj) ?: return@firstOrNull false
                b.top < maxY
            }
        } ?: return false
        if (!safeClick(badge)) return false
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        val headphonesOption = findOnScreenByTextStartsWithAny(
            device,
            listOf("Tai nghe", "Headphones"),
            FIND_TIMEOUT_MS,
        )
        if ((headphonesOption == null) || !safeClick(headphonesOption)) {
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
            return false
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        return true
    }

    private fun exerciseEqPresetsDialog(device: UiDevice) {
        val presetBtn = findOnScreenByTextStartsWithAny(
            device,
            listOf("Phẳng", "Flat", "Tùy chỉnh", "Custom", "Preset", "Cài đặt sẵn"),
            SHORT_FIND_TIMEOUT_MS,
        ) ?: return
        if (!safeClick(presetBtn)) return
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(STEP_SETTLE_MS)
        if (findOnScreenByTextStartsWithAny(device, listOf("Bass", "Vocal", "Rock", "Jazz", "Flat", "Phẳng"), SHORT_FIND_TIMEOUT_MS) != null) {
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(250L)
        }
    }

    // ═══ Settings Journey Helpers ═══
    private fun isOnSettingsRoot(device: UiDevice): Boolean =
        (findTopLeftBackButton(device) != null) &&
            (findOnScreenByTextStartsWithAny(
                device,
                listOf(
                    "Giao diện", "Appearance",
                    "Tùy chọn phát", "Playback options",
                    "Gỡ lỗi", "Debugging",
                    "Sao lưu và khôi phục", "Backup & Restore",
                ),
                SHORT_FIND_TIMEOUT_MS,
            ) != null)

    private fun ensureOnSettingsRoot(device: UiDevice): Boolean {
        if (isOnSettingsRoot(device)) return true
        if (findTopLeftBackButton(device) == null) {
            val settingsBtn = findHeaderButtonByAnyDesc(device, DESC_SETTINGS, FIND_TIMEOUT_MS) ?: return false
            if (!safeClick(settingsBtn)) return false
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(600L)
            if (isOnSettingsRoot(device)) return true
        }
        repeat(3) {
            if (isOnSettingsRoot(device)) return true
            pressBackWithSettle(device)
        }
        if (!isOnSettingsRoot(device) && (findTopLeftBackButton(device) == null)) {
            findHeaderButtonByAnyDesc(device, DESC_SETTINGS, FIND_TIMEOUT_MS)?.let(::safeClick)
            device.waitForIdle(IDLE_TIMEOUT_MS)
            SystemClock.sleep(600L)
        }
        return isOnSettingsRoot(device)
    }

    private fun exerciseAboutAndLicenses(device: UiDevice) {
        if (!ensureOnSettingsRoot(device)) return
        scrollScreenUp(device)
        scrollScreenUp(device)
        if (!clickByAnyTextScrollable(device, listOf("PlayDepth"))) return
        SystemClock.sleep(550L)
        scrollScreenDown(device)
        scrollScreenDown(device)
        if (clickByAnyTextScrollable(device, listOf("Giấy phép mã nguồn mở", "Open-source licenses"))) {
            SystemClock.sleep(550L)
            flingScreenDown(device)
            flingScreenUp(device)
            if (clickFirstContentItem(device)) {
                SystemClock.sleep(450L)
                scrollScreenDown(device)
                pressBackWithSettle(device)
            }
            pressBackWithSettle(device)
        }
        pressBackWithSettle(device)
    }

    private fun exerciseSettingsCategoryWithNested(
        device: UiDevice,
        categoryLabels: List<String>,
        nestedPages: List<List<String>>,
    ) {
        if (!ensureOnSettingsRoot(device)) return
        if (!clickByAnyTextScrollable(device, categoryLabels)) return
        SystemClock.sleep(550L)
        scrollScreenDown(device)
        scrollScreenDown(device)
        scrollScreenUp(device)
        scrollScreenUp(device)

        for (nestedLabels in nestedPages) {
            if (!clickByAnyTextScrollable(device, nestedLabels)) continue
            SystemClock.sleep(550L)
            scrollScreenDown(device)
            scrollScreenUp(device)
            pressBackWithSettle(device)
        }

        pressBackWithSettle(device)
    }

    private fun exerciseAudioSettingsCategory(device: UiDevice) {
        if (!ensureOnSettingsRoot(device)) return
        if (!clickByAnyTextScrollable(device, listOf("Âm thanh", "Audio"))) return
        SystemClock.sleep(550L)

        if (clickByAnyTextScrollable(device, listOf("Bluetooth"))) {
            SystemClock.sleep(550L)
            scrollScreenDown(device)
            scrollScreenDown(device)
            scrollScreenUp(device)
            pressBackWithSettle(device)
        }

        if (clickByAnyTextScrollable(device, listOf("USB DAC"))) {
            SystemClock.sleep(550L)
            if (clickByAnyTextScrollable(device, listOf("Thống kê DAC", "DAC Statistics"))) {
                SystemClock.sleep(550L)
                scrollScreenDown(device)
                scrollScreenUp(device)
                pressBackWithSettle(device)
            }
            scrollScreenDown(device)
            scrollScreenUp(device)
            pressBackWithSettle(device)
        }

        pressBackWithSettle(device)
    }

    private fun exerciseLibrarySettingsCategory(device: UiDevice) {
        if (!ensureOnSettingsRoot(device)) return
        if (!clickByAnyTextScrollable(device, listOf("Quản lý thư viện", "Library management"))) return
        SystemClock.sleep(550L)
        scrollScreenDown(device)
        scrollScreenUp(device)

        if (clickByAnyTextScrollable(device, listOf("Lưu trữ đám mây", "Cloud Storage"))) {
            SystemClock.sleep(550L)
            scrollScreenDown(device)
            scrollScreenUp(device)
            val addAccountBtn = findOnScreenByTextStartsWithAny(
                device,
                listOf("Thêm tài khoản", "Add account", "Thêm máy chủ", "Add server"),
                SHORT_FIND_TIMEOUT_MS,
            )
            if ((addAccountBtn != null) && safeClick(addAccountBtn)) {
                device.waitForIdle(IDLE_TIMEOUT_MS)
                SystemClock.sleep(STEP_SETTLE_MS)
                pressBackWithSettle(device)
            }
            pressBackWithSettle(device)
        }

        pressBackWithSettle(device)
    }

    // ═══ Navigation & Scroll Helpers ═══
    private fun pressBackWithSettle(device: UiDevice) {
        device.pressBack()
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(550L)
    }

    private fun navigateBackOneLevel(device: UiDevice) {
        pressBackWithSettle(device)
    }

    private fun navigateBackToLibrary(device: UiDevice) {
        repeat(5) {
            if (findTopLeftBackButton(device) == null) return
            if (device.currentPackageName != targetPackage) return
            pressBackWithSettle(device)
        }
    }

    private fun findHeaderButtonByAnyDesc(
        device: UiDevice,
        descriptions: List<String>,
        timeoutMs: Long,
    ): UiObject2? {
        val maxY = (device.displayHeight * 0.16f).toInt()
        val maxX = device.displayWidth
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            for (desc in descriptions) {
                val match = device.findObjects(By.desc(desc)).firstOrNull { obj ->
                    val b = safeVisibleBounds(obj) ?: return@firstOrNull false
                    (b.left >= 0) && (b.right <= maxX) && (b.top < maxY) && (b.width() > 0) && (b.height() > 0)
                }
                if (match != null) return match
            }
            if (SystemClock.uptimeMillis() >= deadline) return null
            SystemClock.sleep(70L)
        }
    }

    private fun findTopLeftBackButton(device: UiDevice): UiObject2? {
        val maxY = (device.displayHeight * 0.16f).toInt()
        val maxX = (device.displayWidth * 0.28f).toInt()
        return DESC_BACK.flatMap { desc -> device.findObjects(By.desc(desc)) }
            .lastOrNull { obj ->
                val b = safeVisibleBounds(obj) ?: return@lastOrNull false
                (b.left >= 0) && (b.left < maxX) && (b.top < maxY) && (b.width() > 0) && (b.height() > 0)
            }
    }

    private fun scrollScreenDown(device: UiDevice) {
        val cx = device.displayWidth / 2
        val startY = (device.displayHeight * 0.74f).toInt()
        val endY = (device.displayHeight * 0.28f).toInt()
        device.swipe(cx, startY, cx, endY, 18)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(200L)
    }

    private fun scrollScreenUp(device: UiDevice) {
        val cx = device.displayWidth / 2
        val startY = (device.displayHeight * 0.28f).toInt()
        val endY = (device.displayHeight * 0.74f).toInt()
        device.swipe(cx, startY, cx, endY, 18)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(200L)
    }

    private fun flingScreenDown(device: UiDevice) {
        val cx = device.displayWidth / 2
        val startY = (device.displayHeight * 0.75f).toInt()
        val endY = (device.displayHeight * 0.24f).toInt()
        device.swipe(cx, startY, cx, endY, 7)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(280L)
    }

    private fun flingScreenUp(device: UiDevice) {
        val cx = device.displayWidth / 2
        val startY = (device.displayHeight * 0.26f).toInt()
        val endY = (device.displayHeight * 0.77f).toInt()
        device.swipe(cx, startY, cx, endY, 7)
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(280L)
    }

    private fun scrollCenterZone(device: UiDevice, down: Boolean) {
        val cx = device.displayWidth / 2
        val yLow = (device.displayHeight * 0.56f).toInt()
        val yHigh = (device.displayHeight * 0.28f).toInt()
        if (down) {
            device.swipe(cx, yLow, cx, yHigh, 14)
        } else {
            device.swipe(cx, yHigh, cx, yLow, 14)
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)
        SystemClock.sleep(200L)
    }

    private fun clickByAnyTextScrollable(device: UiDevice, prefixes: List<String>): Boolean {
        findOnScreenByTextStartsWithAny(device, prefixes, SHORT_FIND_TIMEOUT_MS)?.let { target ->
            if (safeClick(target)) {
                device.waitForIdle(IDLE_TIMEOUT_MS)
                return true
            }
        }
        repeat(MAX_SCROLL_SEARCH_STEPS) {
            scrollScreenDown(device)
            findOnScreenByTextStartsWithAny(device, prefixes, SHORT_FIND_TIMEOUT_MS)?.let { target ->
                if (safeClick(target)) {
                    device.waitForIdle(IDLE_TIMEOUT_MS)
                    return true
                }
            }
        }
        repeat(MAX_SCROLL_SEARCH_STEPS) {
            scrollScreenUp(device)
            findOnScreenByTextStartsWithAny(device, prefixes, SHORT_FIND_TIMEOUT_MS)?.let { target ->
                if (safeClick(target)) {
                    device.waitForIdle(IDLE_TIMEOUT_MS)
                    return true
                }
            }
        }
        return false
    }

    private fun findOnScreenByTextStartsWithAny(
        device: UiDevice,
        prefixes: List<String>,
        timeoutMs: Long,
    ): UiObject2? {
        val minY = (device.displayHeight * 0.08f).toInt()
        val maxY = (device.displayHeight * 0.94f).toInt()
        val maxX = device.displayWidth

        fun scanOnce(): UiObject2? {
            for (prefix in prefixes) {
                val match = device.findObjects(By.textStartsWith(prefix))
                    .lastOrNull { obj ->
                        val b = safeVisibleBounds(obj) ?: return@lastOrNull false
                        (b.left >= 0) &&
                            (b.right <= maxX) &&
                            (b.top >= minY) &&
                            (b.bottom <= maxY) &&
                            (b.width() > 0) &&
                            (b.height() > 0)
                    }
                if (match != null) return match
            }
            return null
        }

        scanOnce()?.let { return it }
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            scanOnce()?.let { return it }
            SystemClock.sleep(70L)
        }
        return null
    }

    private fun findByAnyDesc(
        device: UiDevice,
        descriptions: List<String>,
        timeoutMs: Long,
    ): UiObject2? = findFirstMatching(device, descriptions.map { By.desc(it) }, timeoutMs)

    private fun findByAnyText(
        device: UiDevice,
        texts: List<String>,
        timeoutMs: Long,
    ): UiObject2? = findFirstMatching(device, texts.map { By.text(it) }, timeoutMs)

    private fun findFirstMatching(
        device: UiDevice,
        selectors: List<BySelector>,
        timeoutMs: Long,
    ): UiObject2? {
        for (selector in selectors) {
            device.findObject(selector)?.let { return it }
        }
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            for (selector in selectors) {
                device.findObject(selector)?.let { return it }
            }
            SystemClock.sleep(70L)
        }
        return null
    }

    private fun safeVisibleBounds(obj: UiObject2): Rect? =
        runCatching { obj.visibleBounds }.getOrNull()

    private fun safeClick(obj: UiObject2): Boolean =
        runCatching { obj.click() }.isSuccess

    private fun safeIsChecked(obj: UiObject2): Boolean =
        runCatching { obj.isChecked }.getOrDefault(false)

    // ═══ Direct ART Profile Collection ═══
    private fun collectProfileDirect(
        testName: String,
        includeInStartupProfile: Boolean,
        iterations: Int,
        device: UiDevice? = null,
        journey: (UiDevice) -> Unit,
    ) {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "Non-root direct ART profile capture requires Android 13 (API 33) or higher."
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiDevice = device ?: UiDevice.getInstance(instrumentation)
        uiDevice.wakeUp()
        grantRuntimePermissions()

        execShell(
            "am broadcast -a androidx.profileinstaller.action.SKIP_FILE " +
                "-e EXTRA_SKIP_FILE_OPERATION WRITE_SKIP_FILE $profileInstallReceiver",
        )

        try {
            val dryRun = InstrumentationRegistry.getArguments()
                .getString("androidx.benchmark.dryRunMode.enable") == "true"
            val runCount = if (dryRun) 1 else iterations
            repeat(runCount) {
                execShell("am force-stop $targetPackage")
                uiDevice.pressHome()
                execShell("am start -W -n $targetPackage/$TARGET_ACTIVITY")
                journey(uiDevice)
                execShell("am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE $profileInstallReceiver")
                SystemClock.sleep(SAVE_PROFILE_SETTLE_MS)
                execShell("am force-stop $targetPackage")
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
                "Extracted ART profile for $targetPackage is empty after '$testName'."
            }

            writeAndReportProfileArtifact(
                testName = testName,
                includeInStartupProfile = includeInStartupProfile,
                profileContent = filteredProfile,
            )
        } finally {
            execShell(
                "am broadcast -a androidx.profileinstaller.action.SKIP_FILE " +
                    "-e EXTRA_SKIP_FILE_OPERATION DELETE_SKIP_FILE $profileInstallReceiver",
            )
        }
    }

    private fun dumpAndReadProfileRules(): String {
        val profFileName = "$targetPackage-primary.prof.txt"
        execShell("pm dump-profiles --dump-classes-and-methods $targetPackage")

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

    private fun execShell(command: String): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        return ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand(command),
        ).bufferedReader().use { it.readText().trim() }
    }
}
