package com.rhreader.app

import com.rhreader.app.data.DocumentAccessHelper
import com.rhreader.app.data.DocumentAccessStatus
import com.rhreader.app.data.SavedDocumentState
import org.junit.Assert.assertEquals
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
}
