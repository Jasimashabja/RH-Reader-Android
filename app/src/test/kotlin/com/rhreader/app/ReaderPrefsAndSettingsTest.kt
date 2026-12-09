package com.rhreader.app

import com.rhreader.app.data.AppBuildInfo
import com.rhreader.app.data.CacheStorageHelper
import com.rhreader.app.data.InMemoryPrefStore
import com.rhreader.app.data.LibraryTheme
import com.rhreader.app.data.PdfLayoutDefault
import com.rhreader.app.data.ReaderDatabase
import com.rhreader.app.data.ReaderPrefs
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.data.SettingsRepository
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderPrefsAndSettingsTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun freshInstallUsesExpectedDefaults() {
    val repo = SettingsRepository(InMemoryPrefStore())
    val p = repo.current
    assertEquals(LibraryTheme.SYSTEM, p.libraryTheme)
    assertEquals(ReadingMode.WHITE, p.defaultReadingMode)
    assertFalse(p.autoDarkAtNight)
    assertEquals(PdfLayoutDefault.CONTINUOUS, p.defaultPdfLayout)
    assertTrue(p.paperAutoTrim)
    assertFalse(p.keepScreenAwake)
    assertEquals(100, p.officeTextScale)
    assertEquals(ReaderPrefs.ALL_RECENT_LIMIT, p.recentLimit)
    assertEquals(0, p.maxSavedFilesForDb)
  }

  @Test
  fun losslessMigrationFromLegacyV88SharedPreferences() {
    val darkUpgrade = SettingsRepository(
      InMemoryPrefStore(
        mapOf(
          SettingsRepository.LEGACY_KEY_DARK_MODE to true,
          SettingsRepository.KEY_MAX_SAVED_FILES to 0,
        ),
      ),
    )
    assertEquals(LibraryTheme.ESPRESSO, darkUpgrade.current.libraryTheme)
    assertEquals(ReaderPrefs.ALL_RECENT_LIMIT, darkUpgrade.current.recentLimit)

    val lightUpgrade = SettingsRepository(
      InMemoryPrefStore(
        mapOf(
          SettingsRepository.LEGACY_KEY_DARK_MODE to false,
          SettingsRepository.KEY_MAX_SAVED_FILES to 20,
        ),
      ),
    )
    assertEquals(LibraryTheme.PAPER, lightUpgrade.current.libraryTheme)
    assertEquals(20, lightUpgrade.current.recentLimit)
    assertEquals(20, lightUpgrade.current.maxSavedFilesForDb)
  }

  @Test
  fun settingsRepositoryPersistsAndReloadsAllFieldsCleanly() {
    val store = InMemoryPrefStore()
    val repo = SettingsRepository(store)
    repo.update {
      it.copy(
        libraryTheme = LibraryTheme.ESPRESSO,
        defaultReadingMode = ReadingMode.PAPER,
        autoDarkAtNight = true,
        defaultPdfLayout = PdfLayoutDefault.SINGLE_PAGE,
        paperAutoTrim = false,
        keepScreenAwake = true,
        officeTextScale = 115,
        recentLimit = 10,
      )
    }

    val reloaded = SettingsRepository(store).current
    assertEquals(LibraryTheme.ESPRESSO, reloaded.libraryTheme)
    assertEquals(ReadingMode.PAPER, reloaded.defaultReadingMode)
    assertTrue(reloaded.autoDarkAtNight)
    assertEquals(PdfLayoutDefault.SINGLE_PAGE, reloaded.defaultPdfLayout)
    assertFalse(reloaded.paperAutoTrim)
    assertTrue(reloaded.keepScreenAwake)
    assertEquals(115, reloaded.officeTextScale)
    assertEquals(10, reloaded.recentLimit)
  }

  @Test
  fun resolveInitialReadingModeCoversAllTwelveCombinations() {
    val modes = listOf(ReadingMode.WHITE, ReadingMode.PAPER, ReadingMode.DARK)
    for (mode in modes) {
      for (autoDark in listOf(false, true)) {
        for (systemNight in listOf(false, true)) {
          val prefs = ReaderPrefs(defaultReadingMode = mode, autoDarkAtNight = autoDark)
          val expected = if (autoDark && systemNight) ReadingMode.DARK else mode
          assertEquals(
            "Failed for mode=$mode autoDark=$autoDark systemNight=$systemNight",
            expected,
            prefs.resolveInitialReadingMode(systemNight),
          )
        }
      }
    }
  }

  @Test
  fun resolveLibraryDarkCoversAllThemesAndSystemModes() {
    assertFalse(ReaderPrefs(libraryTheme = LibraryTheme.SYSTEM).resolveLibraryDark(isSystemNight = false))
    assertTrue(ReaderPrefs(libraryTheme = LibraryTheme.SYSTEM).resolveLibraryDark(isSystemNight = true))
    assertFalse(ReaderPrefs(libraryTheme = LibraryTheme.PAPER).resolveLibraryDark(isSystemNight = false))
    assertFalse(ReaderPrefs(libraryTheme = LibraryTheme.PAPER).resolveLibraryDark(isSystemNight = true))
    assertTrue(ReaderPrefs(libraryTheme = LibraryTheme.ESPRESSO).resolveLibraryDark(isSystemNight = false))
    assertTrue(ReaderPrefs(libraryTheme = LibraryTheme.ESPRESSO).resolveLibraryDark(isSystemNight = true))
  }

  @Test
  fun officeTextScaleSanitizesInvalidValuesAndPreservesValidPresets() {
    for (valid in intArrayOf(90, 100, 115, 130)) {
      assertEquals(valid, ReaderPrefs.sanitizeOfficeTextScale(valid))
      val repo = SettingsRepository(InMemoryPrefStore(mapOf(SettingsRepository.KEY_OFFICE_TEXT_SCALE to valid)))
      assertEquals(valid, repo.current.officeTextScale)
    }
    for (invalid in intArrayOf(-50, 0, 75, 105, 150, 999)) {
      assertEquals(100, ReaderPrefs.sanitizeOfficeTextScale(invalid))
      val repo = SettingsRepository(InMemoryPrefStore(mapOf(SettingsRepository.KEY_OFFICE_TEXT_SCALE to invalid)))
      assertEquals(100, repo.current.officeTextScale)
    }
  }

  @Test
  fun recentLimitPruningPreservesStarredItemsAndBookmarks() {
    fun doc(id: String, ms: Long, pinned: Boolean, bookmarks: List<Int> = emptyList()) =
      SavedDocumentState(
        uriKey = "content://doc/$id",
        displayName = "$id.pdf",
        extension = "pdf",
        pageIndex = 2,
        totalPages = 20,
        scrollY = 0,
        zoom = 1f,
        darkMode = false,
        singlePageMode = false,
        lastOpenedMs = ms,
        savedReadingMode = ReadingMode.PAPER,
        pinned = pinned,
        bookmarks = bookmarks,
      )

    val items = listOf(
      doc("star_old", 100L, pinned = true, bookmarks = listOf(1, 5, 12)),
      doc("star_older", 50L, pinned = true, bookmarks = listOf(0)),
      doc("rec_1", 1000L, pinned = false),
      doc("rec_2", 2000L, pinned = false),
      doc("rec_3", 3000L, pinned = false),
      doc("rec_4", 4000L, pinned = false),
      doc("rec_5", 5000L, pinned = false),
      doc("rec_6", 6000L, pinned = false),
    )

    val (kept, removed) = ReaderDatabase.pruneRecentsPreservingStarred(items, maxUnpinned = 3)
    assertEquals(3, removed)
    assertEquals(5, kept.size)
    val starredKept = kept.filter { it.pinned }
    assertEquals(2, starredKept.size)
    assertEquals(listOf(1, 5, 12), starredKept.first { it.uriKey == "content://doc/star_old" }.bookmarks)
    assertEquals(listOf(0), starredKept.first { it.uriKey == "content://doc/star_older" }.bookmarks)
    val unpinnedKeys = kept.filter { !it.pinned }.map { it.uriKey }
    assertEquals(listOf("content://doc/rec_6", "content://doc/rec_5", "content://doc/rec_4"), unpinnedKeys)
  }

  @Test
  fun cacheClearDeletesOnlyCoverAndTempFilesAndFormatsBytesAccurately() {
    val cacheRoot = tempFolder.newFolder("app_cache")
    val thumbDir = File(cacheRoot, CacheStorageHelper.THUMB_DIR_NAME)
    thumbDir.mkdirs()
    val thumb1 = File(thumbDir, "abc123.webp")
    thumb1.writeBytes(ByteArray(2048))
    val tempPdf = File(cacheRoot, "rh_pdf_999.pdf")
    tempPdf.writeBytes(ByteArray(4096))
    val tempDoc = File(cacheRoot, "rh_doc_888.docx")
    tempDoc.writeBytes(ByteArray(1024))
    val unrelatedDb = File(cacheRoot, "rh_reader.db")
    unrelatedDb.writeBytes(ByteArray(8192))

    assertEquals(7168L, CacheStorageHelper.computeCoverAndTempBytes(cacheRoot))

    val freed = CacheStorageHelper.clearCoverAndTempCache(cacheRoot)
    assertEquals(7168L, freed)
    assertFalse(thumb1.exists())
    assertFalse(tempPdf.exists())
    assertFalse(tempDoc.exists())
    assertTrue("Unrelated file must never be deleted", unrelatedDb.exists())
    assertEquals(0L, CacheStorageHelper.computeCoverAndTempBytes(cacheRoot))

    assertEquals("0 B", CacheStorageHelper.formatByteSize(0L))
    assertEquals("0 B", CacheStorageHelper.formatByteSize(-10L))
    assertEquals("512 B", CacheStorageHelper.formatByteSize(512L))
    assertEquals("1.5 KB", CacheStorageHelper.formatByteSize(1536L))
    assertEquals("2.5 MB", CacheStorageHelper.formatByteSize(2_621_440L))
  }

  @Test
  fun readingModeSqliteEncodingRoundTripsAllModesAndNull() {
    assertNull(ReaderDatabase.decodeReadingMode(-1))
    assertEquals(-1, ReaderDatabase.encodeReadingMode(null))
    for (mode in ReadingMode.entries) {
      val code = ReaderDatabase.encodeReadingMode(mode)
      assertEquals(mode, ReaderDatabase.decodeReadingMode(code))
    }
  }

  @Test
  fun countBookmarksFastMatchesParseBookmarksWithoutAllocatingLists() {
    assertEquals(0, ReaderDatabase.countBookmarksFast(null))
    assertEquals(0, ReaderDatabase.countBookmarksFast(""))
    assertEquals(0, ReaderDatabase.countBookmarksFast("   "))
    assertEquals(1, ReaderDatabase.countBookmarksFast("5"))
    assertEquals(4, ReaderDatabase.countBookmarksFast("0, 3, 12, 42"))
    assertEquals(3, ReaderDatabase.countBookmarksFast("1,,7,9,"))
  }

  @Test
  fun hapticFeedbackDefaultsEnabledAndPersistsToggleAcrossRestarts() {
    val store = InMemoryPrefStore()
    val repo = SettingsRepository(store)
    assertTrue(repo.current.hapticFeedback)

    repo.update { it.copy(hapticFeedback = false) }
    assertFalse(repo.current.hapticFeedback)

    val reloaded = SettingsRepository(store).current
    assertFalse(reloaded.hapticFeedback)

    repo.update { it.copy(hapticFeedback = true) }
    assertTrue(SettingsRepository(store).current.hapticFeedback)
  }

  @Test
  fun appBuildInfoFormatsEngineSummaryAndDiagnosticReportCleanly() {
    assertEquals("RH-Reader", AppBuildInfo.APP_NAME)
    assertEquals("Jasim Ashabja", AppBuildInfo.CREATOR)
    assertEquals("MIT License", AppBuildInfo.LICENSE_NAME)
    assertEquals("v${AppBuildInfo.VERSION_NAME}", AppBuildInfo.versionDisplay)
    assertEquals("v${AppBuildInfo.VERSION_NAME} (${AppBuildInfo.VERSION_CODE})", AppBuildInfo.versionBuildDisplay)

    assertEquals("arm64-v8a · C11 NEON · 16 KB ELF", AppBuildInfo.formatEngineSummary("arm64-v8a", nativeKernelReady = true))
    assertEquals("x86_64 · Kotlin Engine · 16 KB ELF", AppBuildInfo.formatEngineSummary("x86_64", nativeKernelReady = false))
    assertEquals("arm64-v8a · C11 NEON · 16 KB ELF", AppBuildInfo.formatEngineSummary("", nativeKernelReady = true))

    val report = AppBuildInfo.formatDiagnosticReport(
      listOf("Creator" to "Jasim Ashabja", "Kernel" to "rh_darkmode.c (C11 NEON)"),
    )
    assertTrue(report.startsWith("RH-Reader ${AppBuildInfo.versionBuildDisplay}\n"))
    assertTrue(report.contains("Creator: Jasim Ashabja\n"))
    assertTrue(report.endsWith("Kernel: rh_darkmode.c (C11 NEON)"))
  }

  @Test
  fun formatShortCertFingerprintFormatsSha256Compactly() {
    val sample = byteArrayOf(
      0x88.toByte(), 0xDC.toByte(), 0xA2.toByte(), 0x3E, 0x08, 0x67, 0x31, 0xA5.toByte(),
      0x62, 0x66, 0x85.toByte(), 0xA0.toByte(), 0x34, 0x53, 0x6D, 0xA1.toByte(),
      0x42, 0x4D, 0xE5.toByte(), 0xC3.toByte(), 0x82.toByte(), 0x06, 0x66, 0xBE.toByte(),
      0xBE.toByte(), 0x8A.toByte(), 0x5A, 0xA8.toByte(), 0x66, 0x12, 0xF8.toByte(), 0x60,
    )
    assertEquals("SHA-256 88:DC:A2…12:F8:60", AppBuildInfo.formatShortCertFingerprint(sample))
    assertEquals("Signed", AppBuildInfo.formatShortCertFingerprint(byteArrayOf(1, 2)))
  }
}
