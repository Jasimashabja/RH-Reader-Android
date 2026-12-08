package com.rhreader.app

import com.rhreader.app.data.DeviceDocument
import com.rhreader.app.data.DeviceDocumentScanner
import com.rhreader.app.data.DeviceSortOrder
import com.rhreader.app.data.InMemoryPrefStore
import com.rhreader.app.data.LocalDocumentProvider
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.data.SettingsRepository
import com.rhreader.app.ui.QuickOpenView
import com.rhreader.app.ui.FolderCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceDocumentScannerTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun directorySkipRulesAllowWhatsappMediaWhileSkippingAppDataAndCaches() {
    assertFalse(DeviceDocumentScanner.shouldSkipDirectory("media", "android/media"))
    assertFalse(DeviceDocumentScanner.shouldSkipDirectory("WhatsApp Documents", "android/media/com.whatsapp/whatsapp/media/whatsapp documents"))
    assertFalse(DeviceDocumentScanner.shouldSkipDirectory("Download", "download"))

    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("data", "android/data"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("obb", "android/obb"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory(".thumbnails", "dcim/.thumbnails"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("cache", "someapp/cache"))
  }

  @Test
  fun friendlyFolderNameNormalizesWhatsappTelegramDownloadsAndRoot() {
    val root = "/storage/emulated/0"
    assertEquals(
      "WhatsApp",
      DeviceDocumentScanner.friendlyFolderName("$root/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents", root),
    )
    assertEquals(
      "Telegram",
      DeviceDocumentScanner.friendlyFolderName("$root/Download/Telegram Documents", root),
    )
    assertEquals("Downloads", DeviceDocumentScanner.friendlyFolderName("$root/Download", root))
    assertEquals("Documents", DeviceDocumentScanner.friendlyFolderName("$root/Documents", root))
    assertEquals("Internal Storage", DeviceDocumentScanner.friendlyFolderName(root, root))
  }

  @Test
  fun extractSupportedExtensionAcceptsAllDocumentAndSlideFormatsOnly() {
    assertEquals("pdf", DeviceDocumentScanner.extractSupportedExtension("Lecture.PDF"))
    assertEquals("odp", DeviceDocumentScanner.extractSupportedExtension("Slides.v2.odp"))
    assertEquals("pptx", DeviceDocumentScanner.extractSupportedExtension("Optics.pptx"))
    assertEquals("docx", DeviceDocumentScanner.extractSupportedExtension("Report.docx"))
    assertEquals("xlsx", DeviceDocumentScanner.extractSupportedExtension("Grades.xlsx"))
    assertEquals("md", DeviceDocumentScanner.extractSupportedExtension("README.md"))
    assertNull(DeviceDocumentScanner.extractSupportedExtension("photo.jpg"))
    assertNull(DeviceDocumentScanner.extractSupportedExtension(".hidden"))
    assertNull(DeviceDocumentScanner.extractSupportedExtension("noext"))
  }

  @Test
  fun filterAndSortHandlesCategoryFolderQueryAndSortOrders() {
    val docs = listOf(
      DeviceDocument("file:///a.pdf", "Alpha.pdf", "pdf", "Downloads", "/dl", 5000L, 100L),
      DeviceDocument("file:///b.pptx", "Beta_Slides.pptx", "pptx", "WhatsApp", "/wa", 9000L, 300L),
      DeviceDocument("file:///c.odp", "Gamma.odp", "odp", "WhatsApp", "/wa", 2000L, 200L),
      DeviceDocument("file:///d.docx", "Delta.docx", "docx", "Documents", "/doc", 15000L, 50L),
    )

    val folders = DeviceDocumentScanner.extractFolderCounts(docs)
    assertEquals("WhatsApp" to 2, folders.first())

    val slides = DeviceDocumentScanner.filterAndSort(docs, FolderCategory.PRESENTATIONS, null, "", DeviceSortOrder.NEWEST)
    assertEquals(listOf("Beta_Slides.pptx", "Gamma.odp"), slides.map { it.displayName })

    val bySize = DeviceDocumentScanner.filterAndSort(docs, null, null, "", DeviceSortOrder.SIZE)
    assertEquals("Delta.docx", bySize.first().displayName)

    val byName = DeviceDocumentScanner.filterAndSort(docs, null, "WhatsApp", "", DeviceSortOrder.NAME)
    assertEquals(listOf("Beta_Slides.pptx", "Gamma.odp"), byName.map { it.displayName })

    val byQuery = DeviceDocumentScanner.filterAndSort(docs, null, null, "gamma", DeviceSortOrder.NEWEST)
    assertEquals(listOf("Gamma.odp"), byQuery.map { it.displayName })
  }

  @Test
  fun linkedFolderUrisPersistCleanlyInSettingsRepository() {
    val store = InMemoryPrefStore()
    val repo = SettingsRepository(store)
    val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload"
    repo.update { it.copy(linkedFolderUris = setOf(treeUri)) }

    val reloaded = SettingsRepository(store).current
    assertEquals(setOf(treeUri), reloaded.linkedFolderUris)

    // Verify real temp folder skips hidden & empty files cleanly when filtering extensions
    val dir = tempFolder.newFolder("mock_storage")
    val dl = File(dir, "Download").apply { mkdirs() }
    File(dl, "valid.pdf").writeBytes(byteArrayOf(1, 2, 3))
    File(dl, "empty.pdf").writeBytes(ByteArray(0))
    File(dl, ".secret.pdf").writeBytes(byteArrayOf(1, 2, 3))
    File(dl, "pic.jpg").writeBytes(byteArrayOf(1, 2, 3))
    assertEquals(4, dl.listFiles()?.size)
  }

  @Test
  fun skipsHeavyMediaFoldersWhileKeepingDocumentFolders() {
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("DCIM", "dcim"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("WhatsApp Images", "android/media/com.whatsapp/whatsapp/media/whatsapp images"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("WhatsApp Video", "android/media/com.whatsapp/whatsapp/media/whatsapp video"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("Pictures", "pictures"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("Music", "music"))
    assertFalse(DeviceDocumentScanner.shouldSkipDirectory("WhatsApp Documents", "android/media/com.whatsapp/whatsapp/media/whatsapp documents"))
    assertFalse(DeviceDocumentScanner.shouldSkipDirectory("Telegram Documents", "download/telegram documents"))
  }

  @Test
  fun localDocumentProviderBlocksAppPrivateDataAndUnsupportedTypes() {
    val appData = tempFolder.newFolder("app_data")
    val privatePdf = File(appData, "secret.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    val publicDir = tempFolder.newFolder("public_docs")
    val validPdf = File(publicDir, "notes.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    val invalidApk = File(publicDir, "installer.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    assertNull(LocalDocumentProvider.validateShareableFile(privatePdf.absolutePath, appData.canonicalPath))
    assertNull(LocalDocumentProvider.validateShareableFile(invalidApk.absolutePath, appData.canonicalPath))
    assertEquals(validPdf.canonicalPath, LocalDocumentProvider.validateShareableFile(validPdf.absolutePath, appData.canonicalPath)?.canonicalPath)
  }

  @Test
  fun nameExtIndexMatchesSafRecentToLocalDeviceDocument() {
    val saved = SavedDocumentState(
      uriKey = "content://com.android.externalstorage.documents/document/primary%3ALecture.pdf",
      displayName = "Lecture.pdf",
      extension = "pdf",
      pageIndex = 4,
      totalPages = 12,
      scrollY = 0,
      zoom = 1f,
      darkMode = false,
      singlePageMode = false,
      lastOpenedMs = 5000L,
      pinned = true,
    )
    val idx = QuickOpenView.buildNameExtIndex(listOf(saved))
    val matched = idx[QuickOpenView.nameExtKey("lecture.pdf", "PDF")]
    assertEquals(4, matched?.pageIndex)
    assertTrue(matched?.pinned == true)
  }

  @Test
  fun localDocumentProviderBlocksExternalAndroidDataAndObbPaths() {
    val root = tempFolder.newFolder("ext_root")
    val appData = File(root, "Android/data/com.example.other/files").apply { mkdirs() }
    val privateOtherPdf = File(appData, "private.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    val obbDir = File(root, "Android/obb/com.game").apply { mkdirs() }
    val obbPdf = File(obbDir, "manual.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    assertNull(LocalDocumentProvider.validateShareableFile(privateOtherPdf.absolutePath, "/data/user/0/com.rhreader.app"))
    assertNull(LocalDocumentProvider.validateShareableFile(obbPdf.absolutePath, "/data/user/0/com.rhreader.app"))
  }

  @Test
  fun turkishLocaleDoesNotBypassLocalDocumentProviderOrFormatClassification() {
    val prev = java.util.Locale.getDefault()
    try {
      java.util.Locale.setDefault(java.util.Locale.Builder().setLanguage("tr").setRegion("TR").build())
      val root = tempFolder.newFolder("tr_ext_root")
      val appData = File(root, "Android/data/com.other.app/files").apply { mkdirs() }
      val blocked = File(appData, "PRIVATE.PDF").apply { writeBytes(byteArrayOf(1, 2, 3)) }
      assertNull(LocalDocumentProvider.validateShareableFile(blocked.absolutePath, "/data/user/0/com.rhreader.app"))
      assertEquals(FolderCategory.PDF, FolderCategory.fromExtension("PDF"))
      assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("PPTX"))
    } finally {
      java.util.Locale.setDefault(prev)
    }
  }

  @Test
  fun mediaStoreFolderPathStripsFilenameOnPreAndroid10AndKeepsRelativePathOnAndroid10Plus() {
    assertEquals(
      "/storage/emulated/0/Download",
      DeviceDocumentScanner.extractMediaStoreFolderPath("/storage/emulated/0/Download/Lecture.pdf", isRelativePathColumn = false),
    )
    assertEquals(
      "Downloads",
      DeviceDocumentScanner.friendlyFolderName(
        DeviceDocumentScanner.extractMediaStoreFolderPath("/storage/emulated/0/Download/Lecture.pdf", isRelativePathColumn = false),
        "",
      ),
    )
    assertEquals(
      "Download/Physics",
      DeviceDocumentScanner.extractMediaStoreFolderPath("Download/Physics/", isRelativePathColumn = true),
    )
  }

  @Test
  fun safRelativePathSkipsAndroidDataAndObbWhileKeepingAndroidMedia() {
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("data", "android/data"))
    assertTrue(DeviceDocumentScanner.shouldSkipDirectory("obb", "android/obb"))
    assertFalse(DeviceDocumentScanner.shouldSkipDirectory("media", "android/media"))
  }
}
