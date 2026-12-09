package com.rhreader.app

import com.rhreader.app.data.DocumentAccessHelper
import com.rhreader.app.data.DocumentAccessStatus
import com.rhreader.app.data.DeviceDocumentScanner
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.ui.FolderCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentAccessTest {
  private fun doc(uriKey: String, name: String, pinned: Boolean = false) =
    SavedDocumentState(
      uriKey = uriKey,
      displayName = name,
      extension = "pdf",
      pageIndex = 2,
      totalPages = 10,
      scrollY = 0,
      zoom = 1f,
      darkMode = false,
      singlePageMode = false,
      lastOpenedMs = 1000L,
      pinned = pinned,
    )

  @Test
  fun ephemeralWhatsappAndNonPersistedContentUrisAreRejectedImmediatelyWithoutProbing() {
    var probeCalls = 0
    val status = DocumentAccessHelper.evaluateSavedUri(
      uriKey = "content://com.whatsapp.provider.media/item/12345",
      persistedReadUris = setOf("content://com.android.externalstorage.documents/document/primary%3Anotes.pdf"),
    ) {
      probeCalls++
      DocumentAccessStatus.ACCESSIBLE
    }
    assertEquals(DocumentAccessStatus.UNAVAILABLE, status)
    assertEquals(0, probeCalls)
  }

  @Test
  fun partitionAccessiblePrunesWhatsappGhostsAndDeletedFilesWhileKeepingValidAndOfflineCloudDocs() {
    val validLocalSaf = "content://com.android.externalstorage.documents/document/primary%3ABook.pdf"
    val deletedLocalSaf = "content://com.android.externalstorage.documents/document/primary%3ADeleted.pdf"
    val offlineDriveSaf = "content://com.google.android.apps.docs.storage/document/acc%3D1%3Bdoc%3D99"
    val whatsappGhost = "content://com.whatsapp.provider.media/item/998877"
    val missingFileUri = "file:///storage/emulated/0/Download/gone.pdf"
    val validFileUri = "file:///storage/emulated/0/Download/local.pdf"

    val items = listOf(
      doc(validLocalSaf, "Book.pdf"),
      doc(deletedLocalSaf, "Deleted.pdf", pinned = true),
      doc(offlineDriveSaf, "CloudSlide.pdf"),
      doc(whatsappGhost, "WA_Notes.pdf"),
      doc(missingFileUri, "gone.pdf"),
      doc(validFileUri, "local.pdf"),
    )

    val persisted = setOf(validLocalSaf, deletedLocalSaf, offlineDriveSaf)
    val (kept, staleKeys) = DocumentAccessHelper.partitionAccessible(items, persisted) { key ->
      when (key) {
        validLocalSaf, validFileUri -> DocumentAccessStatus.ACCESSIBLE
        offlineDriveSaf -> DocumentAccessStatus.TRANSIENT_ERROR
        else -> DocumentAccessStatus.UNAVAILABLE
      }
    }

    assertEquals(listOf(validLocalSaf, offlineDriveSaf, validFileUri), kept.map { it.uriKey })
    assertEquals(listOf(deletedLocalSaf, whatsappGhost, missingFileUri), staleKeys)
  }

  @Test
  fun safLinkedFolderChildUrisAndMediaStoreUrisArePreservedAcrossRefreshes() {
    val persistedTree = "content://com.android.externalstorage.documents/tree/primary%3ADownload"
    val linkedChildDoc = "$persistedTree/document/primary%3ADownload%2FNotes.pdf"
    val unlinkedTreeChild = "content://com.android.externalstorage.documents/tree/primary%3AOther/document/primary%3AOther%2FDoc.pdf"
    val mediaStoreDoc = "content://media/external/file/42"

    val persisted = setOf(persistedTree)
    val items = listOf(
      doc(linkedChildDoc, "Notes.pdf", pinned = true),
      doc(unlinkedTreeChild, "Doc.pdf"),
      doc(mediaStoreDoc, "Downloaded.pdf"),
    )
    val (kept, stale) = DocumentAccessHelper.partitionAccessible(items, persisted) {
      DocumentAccessStatus.ACCESSIBLE
    }
    assertEquals(listOf(linkedChildDoc, mediaStoreDoc), kept.map { it.uriKey })
    assertEquals(listOf(unlinkedTreeChild), stale)
  }

  @Test
  fun partitionAccessibleAutomaticallyPrunesSavedUnsupportedMediaFiles() {
    val validPdf = "content://com.android.externalstorage.documents/document/primary%3ALecture.pdf"
    val badMp4 = "content://com.android.externalstorage.documents/document/primary%3AVID-20261206-WA0004.mp4"
    val badPng = "content://com.android.externalstorage.documents/document/primary%3AScreenshot.png"
    val badJpeg = "content://com.android.externalstorage.documents/document/primary%3AIMG-0014.jpeg"
    val badJpg = "file:///storage/emulated/0/DCIM/IMG-0012.jpg"

    val items = listOf(
      SavedDocumentState(badMp4, "VID-20261206-WA0004.mp4", "mp4", 0, 0, 0, 1f, false, false, 4000L),
      SavedDocumentState(badPng, "Screenshot.png", "png", 0, 0, 0, 1f, false, false, 3000L),
      SavedDocumentState(badJpeg, "IMG-0014.jpeg", "jpeg", 0, 0, 0, 1f, false, false, 2000L),
      SavedDocumentState(badJpg, "IMG-0012.jpg", "jpg", 0, 0, 0, 1f, false, false, 1500L),
      SavedDocumentState(validPdf, "Lecture.pdf", "pdf", 2, 10, 0, 1f, false, false, 1000L),
    )
    val persisted = setOf(validPdf, badMp4, badPng, badJpeg)
    val (kept, stale) = DocumentAccessHelper.partitionAccessible(items, persisted) {
      DocumentAccessStatus.ACCESSIBLE
    }
    assertEquals(listOf(validPdf), kept.map { it.uriKey })
    assertEquals(listOf(badMp4, badPng, badJpeg, badJpg), stale)
  }

  @Test
  fun plainTextBinarySnifferRejectsMp4PngJpegZipAndAcceptsUtf8Text() {
    val mp4 = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte())
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
    val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
    val plain = "Hello RH-Reader notes\nLine 2\tindented".toByteArray(Charsets.UTF_8)

    assertFalse(DocumentAccessHelper.isLikelyPlainTextBytes(mp4, mp4.size))
    assertFalse(DocumentAccessHelper.isLikelyPlainTextBytes(png, png.size))
    assertFalse(DocumentAccessHelper.isLikelyPlainTextBytes(jpeg, jpeg.size))
    assertFalse(DocumentAccessHelper.isLikelyPlainTextBytes(zip, zip.size))
    assertTrue(DocumentAccessHelper.isLikelyPlainTextBytes(plain, plain.size))

    assertTrue(DocumentAccessHelper.isSupportedExtension("pdf"))
    assertTrue(DocumentAccessHelper.isSupportedExtension(".ODP"))
    assertFalse(DocumentAccessHelper.isSupportedExtension("mp4"))
    assertFalse(DocumentAccessHelper.isSupportedExtension("png"))
    assertFalse(DocumentAccessHelper.isSupportedExtension("jpeg"))
    assertFalse(DocumentAccessHelper.isSupportedExtension("jpg"))
  }

  @Test
  fun describeUnsupportedFileAdaptsCopyByMediaTypeAndKeepsSingleExtensionRegistry() {
    assertEquals("Can’t play .mp4 videos", DocumentAccessHelper.describeUnsupportedFile("mp4", "video/mp4", true).title)
    assertEquals("Can’t view .png images", DocumentAccessHelper.describeUnsupportedFile("PNG", "image/png", true).title)
    assertEquals("Can’t play .mp3 audio", DocumentAccessHelper.describeUnsupportedFile("mp3", "audio/mpeg", false).title)
    assertEquals("Can’t open .zip archives", DocumentAccessHelper.describeUnsupportedFile("zip", "application/zip", false).title)
    assertEquals("Can’t install .apk packages", DocumentAccessHelper.describeUnsupportedFile("apk", null, false).title)
    assertEquals("Can’t open .epub files", DocumentAccessHelper.describeUnsupportedFile("epub", null, false).title)
    assertEquals("File format not supported", DocumentAccessHelper.describeUnsupportedFile("", null, false).title)

    assertTrue(DocumentAccessHelper.describeUnsupportedFile("mp4", "video/mp4", true).body.contains("Open it in another app"))
    assertFalse(DocumentAccessHelper.describeUnsupportedFile("mp4", "video/mp4", false).body.contains("Open it in another app"))

    // Verify single source of truth across DocumentAccessHelper, DeviceDocumentScanner, and FolderCategory
    assertEquals(DocumentAccessHelper.SUPPORTED_EXTENSIONS, DeviceDocumentScanner.SUPPORTED_EXTENSIONS)
    for (ext in DocumentAccessHelper.SUPPORTED_EXTENSIONS) {
      assertTrue("Expected $ext to map to a primary folder", FolderCategory.fromExtension(ext) != FolderCategory.OTHER)
    }
  }

  @Test
  fun extensionExtractionAndMimeHelpersHandleVersionedTitlesAndNoisyMimes() {
    assertEquals("pdf", DocumentAccessHelper.extractFileExtension("Lecture.v2.1.PDF"))
    assertEquals("", DocumentAccessHelper.extractFileExtension("Ch 1.2 Notes"))
    assertEquals("", DocumentAccessHelper.extractFileExtension(".hidden"))
    assertEquals("", DocumentAccessHelper.extractFileExtension("README"))

    assertEquals("apk", DocumentAccessHelper.friendlyExtensionFromMime("application/vnd.android.package-archive"))
    assertEquals("epub", DocumentAccessHelper.friendlyExtensionFromMime("application/epub+zip"))
    assertEquals("odt", DocumentAccessHelper.friendlyExtensionFromMime("application/vnd.oasis.opendocument.text"))
    assertEquals("", DocumentAccessHelper.friendlyExtensionFromMime("application/octet-stream"))

    assertEquals("video/mp4", DocumentAccessHelper.guessExternalMimeType("mp4", "application/octet-stream"))
    assertEquals("image/png", DocumentAccessHelper.guessExternalMimeType("png", null))
    assertEquals("video/quicktime", DocumentAccessHelper.guessExternalMimeType("mov", "video/quicktime"))
  }

  @Test
  fun slideShowExtensionsAreRecognizedAndSupported() {
    assertTrue(DocumentAccessHelper.isSupportedExtension("ppsx"))
    assertTrue(DocumentAccessHelper.isSupportedExtension("ppsm"))
    assertTrue(DocumentAccessHelper.isSupportedExtension("pps"))
    assertTrue(DocumentAccessHelper.isSlideShowExtension("PPSX"))
    assertTrue(DocumentAccessHelper.isSlideShowExtension(".ppsm"))
    assertTrue(DocumentAccessHelper.isSlideShowExtension("pps"))
    assertFalse(DocumentAccessHelper.isSlideShowExtension("pptx"))
    assertFalse(DocumentAccessHelper.isSlideShowExtension("pdf"))
  }
}
