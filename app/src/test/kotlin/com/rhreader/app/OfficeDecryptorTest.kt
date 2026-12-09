package com.rhreader.app

import com.rhreader.app.converter.OfficeDecryptor
import com.rhreader.app.converter.OfficePasswordRequiredException
import com.rhreader.app.converter.PptxToHtml
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class OfficeDecryptorTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun buildMinimalPpsxZipBytes(slideText: String): ByteArray {
    val bos = ByteArrayOutputStream()
    ZipOutputStream(bos).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="12192000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="9144000" cy="1828800"/></a:xfrm></p:spPr>
                <p:txBody><a:bodyPr/><a:p><a:r><a:t>$slideText</a:t></a:r></a:p></p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }
    return bos.toByteArray()
  }

  private fun le32(v: Int): ByteArray =
    ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

  private fun resize(src: ByteArray, len: Int, pad: Byte = 0x36.toByte()): ByteArray {
    val out = ByteArray(len) { pad }
    System.arraycopy(src, 0, out, 0, minOf(src.size, len))
    return out
  }

  private fun buildAgileStreams(plainZip: ByteArray, password: String, spinCount: Int = 32): Pair<ByteArray, ByteArray> {
    val keyDataSalt = ByteArray(16) { (0x10 + it).toByte() }
    val pkeSalt = ByteArray(16) { (0x40 + it).toByte() }
    val verifierInput = ByteArray(16) { (0x70 + it).toByte() }
    val secretKey = ByteArray(32) { (0xA0 + it).toByte() }

    val md = MessageDigest.getInstance("SHA-512")
    md.update(pkeSalt)
    md.update(password.toByteArray(Charsets.UTF_16LE))
    var h = md.digest()
    for (i in 0 until spinCount) {
      md.reset()
      md.update(le32(i))
      md.update(h)
      h = md.digest()
    }

    fun derive(blockKey: ByteArray): ByteArray {
      md.reset()
      md.update(h)
      md.update(blockKey)
      return resize(md.digest(), 32)
    }

    fun enc(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
      val c = Cipher.getInstance("AES/CBC/NoPadding")
      c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
      return c.doFinal(data)
    }

    val blkIn = byteArrayOf(0xFE.toByte(), 0xA7.toByte(), 0xD2.toByte(), 0x76, 0x3B, 0x4B, 0x9E.toByte(), 0x79)
    val blkVal = byteArrayOf(0xD7.toByte(), 0xAA.toByte(), 0x0F, 0x6D, 0x30, 0x61, 0x34, 0x4E)
    val blkKey = byteArrayOf(0x14, 0x6E, 0x0B, 0xE7.toByte(), 0xAB.toByte(), 0xAC.toByte(), 0xD0.toByte(), 0xD6.toByte())

    md.reset()
    val verHash = md.digest(verifierInput)
    val encVerIn = enc(derive(blkIn), pkeSalt, verifierInput)
    val encVerVal = enc(derive(blkVal), pkeSalt, verHash)
    val encKeyVal = enc(derive(blkKey), pkeSalt, secretKey)

    val b64 = Base64.getEncoder()
    val xml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
      <encryption xmlns="http://schemas.microsoft.com/office/2006/encryption" xmlns:p="http://schemas.microsoft.com/office/2006/keyEncryptor/password">
        <keyData saltSize="16" blockSize="16" keyBits="256" hashSize="64" cipherAlgorithm="AES" cipherChaining="ChainingModeCBC" hashAlgorithm="SHA512" saltValue="${b64.encodeToString(keyDataSalt)}"/>
        <keyEncryptors>
          <keyEncryptor uri="http://schemas.microsoft.com/office/2006/keyEncryptor/password">
            <p:encryptedKey spinCount="$spinCount" saltSize="16" blockSize="16" keyBits="256" hashSize="64" cipherAlgorithm="AES" cipherChaining="ChainingModeCBC" hashAlgorithm="SHA512" saltValue="${b64.encodeToString(pkeSalt)}" encryptedVerifierHashInput="${b64.encodeToString(encVerIn)}" encryptedVerifierHashValue="${b64.encodeToString(encVerVal)}" encryptedKeyValue="${b64.encodeToString(encKeyVal)}"/>
          </keyEncryptor>
        </keyEncryptors>
      </encryption>""".trimIndent()

    val infoOut = ByteArrayOutputStream()
    infoOut.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(4).putShort(4).putInt(0x40).array())
    infoOut.write(xml.toByteArray(Charsets.UTF_8))

    val pkgOut = ByteArrayOutputStream()
    pkgOut.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(plainZip.size.toLong()).array())
    var pos = 0
    var seg = 0
    while (pos < plainZip.size) {
      val len = minOf(4096, plainZip.size - pos)
      val padded = ((len + 15) / 16) * 16
      val chunk = ByteArray(padded)
      System.arraycopy(plainZip, pos, chunk, 0, len)
      md.reset()
      md.update(keyDataSalt)
      md.update(le32(seg))
      val iv = resize(md.digest(), 16)
      pkgOut.write(enc(secretKey, iv, chunk))
      pos += len
      seg++
    }
    return infoOut.toByteArray() to pkgOut.toByteArray()
  }

  private fun buildStandardStreams(plainZip: ByteArray, password: String): Pair<ByteArray, ByteArray> {
    val salt = ByteArray(16) { (0x21 + it).toByte() }
    val verifier = ByteArray(16) { (0x55 + it).toByte() }
    val md = MessageDigest.getInstance("SHA-1")
    md.update(salt)
    md.update(password.toByteArray(Charsets.UTF_16LE))
    var h = md.digest()
    for (i in 0 until 50_000) {
      md.reset()
      md.update(le32(i))
      md.update(h)
      h = md.digest()
    }
    md.reset()
    md.update(h)
    md.update(le32(0))
    val hFinal = md.digest()
    val buf1 = ByteArray(64) { 0x36.toByte() }
    val buf2 = ByteArray(64) { 0x5C.toByte() }
    for (i in hFinal.indices) {
      buf1[i] = (buf1[i].toInt() xor hFinal[i].toInt()).toByte()
      buf2[i] = (buf2[i].toInt() xor hFinal[i].toInt()).toByte()
    }
    md.reset()
    val x1 = md.digest(buf1)
    md.reset()
    val x2 = md.digest(buf2)
    val aesKey = (x1 + x2).copyOf(16)

    val ecb = Cipher.getInstance("AES/ECB/NoPadding")
    ecb.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
    val encVer = ecb.doFinal(verifier)
    md.reset()
    val verHash32 = resize(md.digest(verifier), 32, 0)
    val encVerHash = ecb.doFinal(verHash32)

    val info = ByteArrayOutputStream()
    info.write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putShort(3).putShort(2).putInt(0x24).putInt(32).array())
    info.write(
      ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(0x24).putInt(0).putInt(0x660E).putInt(0x8004).putInt(128).putInt(0x18).putInt(0).putInt(0).array(),
    )
    info.write(le32(16))
    info.write(salt)
    info.write(encVer)
    info.write(le32(20))
    info.write(encVerHash)

    val pkg = ByteArrayOutputStream()
    pkg.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(plainZip.size.toLong()).array())
    val padded = ((plainZip.size + 15) / 16) * 16
    val plainBuf = ByteArray(padded)
    System.arraycopy(plainZip, 0, plainBuf, 0, plainZip.size)
    pkg.write(ecb.doFinal(plainBuf))
    return info.toByteArray() to pkg.toByteArray()
  }

  @Test
  fun autoUnlocksPowerPointReadOnlyModifyProtectedPpsxSilently() {
    val zipBytes = buildMinimalPpsxZipBytes("Semiconductors Physics Notes")
    val (encInfo, encPkg) = buildAgileStreams(zipBytes, "/01Hannes Ruescher/01")
    val outZip = tempFolder.newFile("unlocked.ppsx")

    OfficeDecryptor.decryptStreamsToFile(encInfo, encPkg, outZip, userPassword = null)
    assertArrayEquals(zipBytes, outZip.readBytes())

    val compiled = PptxToHtml.compile(outZip)
    assertTrue(compiled.isSlideDeck)
    assertEquals(1, compiled.slides.size)
    assertTrue(compiled.renderSingleSlideForWebView(0, ReadingMode.WHITE).contains("Semiconductors Physics Notes"))
  }

  @Test
  fun autoUnlocksVelvetSweatshopEncryptedPackageSilently() {
    val zipBytes = buildMinimalPpsxZipBytes("Velvet Protected Deck")
    val (encInfo, encPkg) = buildAgileStreams(zipBytes, "VelvetSweatshop")
    val outZip = tempFolder.newFile("unlocked_velvet.ppsx")

    OfficeDecryptor.decryptStreamsToFile(encInfo, encPkg, outZip, userPassword = null)
    assertArrayEquals(zipBytes, outZip.readBytes())
  }

  @Test
  fun agileUserPasswordPromptRejectsWrongPasswordAndUnlocksWithCorrectPassword() {
    val zipBytes = buildMinimalPpsxZipBytes("Locked Exam Slides")
    val (encInfo, encPkg) = buildAgileStreams(zipBytes, "Physics2026!")
    val outZip = tempFolder.newFile("unlocked_user.ppsx")

    try {
      OfficeDecryptor.decryptStreamsToFile(encInfo, encPkg, outZip, userPassword = null)
      fail("Expected OfficePasswordRequiredException")
    } catch (ex: OfficePasswordRequiredException) {
      assertFalse(ex.wrongPassword)
    }

    try {
      OfficeDecryptor.decryptStreamsToFile(encInfo, encPkg, outZip, userPassword = "WrongPassword")
      fail("Expected OfficePasswordRequiredException with wrongPassword=true")
    } catch (ex: OfficePasswordRequiredException) {
      assertTrue(ex.wrongPassword)
    }

    OfficeDecryptor.decryptStreamsToFile(encInfo, encPkg, outZip, userPassword = "Physics2026!")
    assertArrayEquals(zipBytes, outZip.readBytes())
  }

  @Test
  fun standardEncryptionAes128EcbDecryptsCleanly() {
    val zipBytes = buildMinimalPpsxZipBytes("Office 2007 Standard Encrypted")
    val (encInfo, encPkg) = buildStandardStreams(zipBytes, "StdPass99")
    val outZip = tempFolder.newFile("unlocked_std.ppsx")

    OfficeDecryptor.decryptStreamsToFile(encInfo, encPkg, outZip, userPassword = "StdPass99")
    assertArrayEquals(zipBytes, outZip.readBytes())
    assertArrayEquals("Hello".toByteArray(Charsets.UTF_8), OfficeDecryptor.decodeBase64("SGVsbG8="))
  }

  @Test
  fun detectDecryptedOoxmlKindIdentifiesPresentationArchiveFromZipEntries() {
    val zipBytes = buildMinimalPpsxZipBytes("Detected Presentation")
    val f = tempFolder.newFile("extensionless_decrypted")
    f.writeBytes(zipBytes)
    assertEquals("pptx", OfficeDecryptor.detectDecryptedOoxmlKind(f))
  }
}
