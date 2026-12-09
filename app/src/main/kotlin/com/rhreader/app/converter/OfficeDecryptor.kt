package com.rhreader.app.converter

import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class OfficePasswordRequiredException(
    val wrongPassword: Boolean = false,
) : RuntimeException(
    if (wrongPassword) "Incorrect password. Please try again."
    else "This file is password-protected. Enter the password to open it.",
)

/**
 * Pure-Kotlin, zero-dependency MS-OFFCRYPTO decryptor for encrypted OOXML packages
 * (`.ppsx`, `.ppsm`, `.pptx`, `.docx`, `.xlsx`, `.xlsm`).
 *
 * Automatically unlocks modify-protected / read-only presentations & workbooks encrypted with
 * Office's built-in default passwords (`""`, `"/01Hannes Ruescher/01"`, `"VelvetSweatshop"`),
 * and supports user-supplied open passwords for both Agile (v4.4) and Standard (v2.2–v4.2) encryption.
 */
internal object OfficeDecryptor {

    private const val MAX_ENCRYPTED_BYTES = 128L * 1024L * 1024L
    private const val MAX_SPIN_COUNT = 2_000_000

    private val DEFAULT_READONLY_PASSWORDS = listOf(
        "",
        "/01Hannes Ruescher/01",
        "VelvetSweatshop",
    )

    // MS-OFFCRYPTO Section 2.3.4.13 fixed 8-byte block keys (Agile Encryption)
    private val BLOCK_KEY_VERIFIER_HASH_INPUT = byteArrayOf(
        0xFE.toByte(), 0xA7.toByte(), 0xD2.toByte(), 0x76, 0x3B, 0x4B, 0x9E.toByte(), 0x79,
    )
    private val BLOCK_KEY_VERIFIER_HASH_VALUE = byteArrayOf(
        0xD7.toByte(), 0xAA.toByte(), 0x0F, 0x6D, 0x30, 0x61, 0x34, 0x4E,
    )
    private val BLOCK_KEY_ENCRYPTED_KEY_VALUE = byteArrayOf(
        0x14, 0x6E, 0x0B, 0xE7.toByte(), 0xAB.toByte(), 0xAC.toByte(), 0xD0.toByte(), 0xD6.toByte(),
    )

    private data class AgileKeyData(
        val blockSize: Int,
        val keyBits: Int,
        val cipherAlgorithm: String,
        val cipherChaining: String,
        val hashAlgorithm: String,
        val saltValue: ByteArray,
    )

    private data class AgilePasswordKeyEncryptor(
        val spinCount: Int,
        val blockSize: Int,
        val keyBits: Int,
        val hashSize: Int,
        val cipherAlgorithm: String,
        val cipherChaining: String,
        val hashAlgorithm: String,
        val saltValue: ByteArray,
        val encryptedVerifierHashInput: ByteArray,
        val encryptedVerifierHashValue: ByteArray,
        val encryptedKeyValue: ByteArray,
    )

    /**
     * Checks if [oleFile] is an MS-OFFCRYPTO encrypted OOXML package (`EncryptionInfo` + `EncryptedPackage`).
     * If NOT encrypted (e.g. a genuine legacy OLE2 `.ppt`/`.pps`/`.doc`/`.xls`), returns `false`.
     * If encrypted, attempts silent auto-decryption (when [userPassword] is null) or decrypts using
     * [userPassword] into [outZipFile] and returns `true`.
     * Throws [OfficePasswordRequiredException] if a valid user password is required.
     */
    /** Detects whether a decrypted OOXML ZIP archive is a presentation (`pptx`), document (`docx`), or workbook (`xlsx`). */
    internal fun detectDecryptedOoxmlKind(zipFile: File): String? =
        runCatching {
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                var inspected = 0
                while (entries.hasMoreElements() && inspected < 512) {
                    val name = entries.nextElement().name.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
                    inspected++
                    when {
                        name.startsWith("ppt/") -> return@use "pptx"
                        name.startsWith("word/") -> return@use "docx"
                        name.startsWith("xl/") -> return@use "xlsx"
                    }
                }
                null
            }
        }.getOrNull()

    fun tryDecryptOle2Package(
        oleFile: File,
        outZipFile: File,
        userPassword: String? = null,
    ): Boolean {
        val fileLen = oleFile.length()
        if (fileLen < 512L || fileLen > MAX_ENCRYPTED_BYTES) return false
        val oleBytes = oleFile.readBytes()
        val streams = LegacyOfficeToHtml.readOleStreams(oleBytes, maxTotalExtractedBytes = MAX_ENCRYPTED_BYTES)
        val encInfo = streams["EncryptionInfo"]
        val encPkg = streams["EncryptedPackage"]
        if (encInfo == null || encPkg == null) {
            if (encInfo != null || encPkg != null) {
                throw IllegalArgumentException("This encrypted Office file is incomplete or corrupted.")
            }
            return false
        }
        decryptStreamsToFile(encInfo, encPkg, outZipFile, userPassword)
        return true
    }

    internal fun decryptStreamsToFile(
        encInfo: ByteArray,
        encPkg: ByteArray,
        outZipFile: File,
        userPassword: String? = null,
    ) {
        if (encInfo.size < 12 || encPkg.size < 8) {
            throw IllegalArgumentException("Invalid encrypted Office container.")
        }
        val hdr = ByteBuffer.wrap(encInfo).order(ByteOrder.LITTLE_ENDIAN)
        val vMajor = hdr.getShort(0).toInt() and 0xFFFF
        val vMinor = hdr.getShort(2).toInt() and 0xFFFF

        val candidates = if (userPassword != null) {
            listOf(userPassword)
        } else {
            DEFAULT_READONLY_PASSWORDS
        }

        if (vMajor == 4 && vMinor == 4) {
            val (keyData, pke) = parseAgileEncryptionInfo(encInfo)
            for (pw in candidates) {
                val secretKey = verifyAndUnlockAgileKey(pw, keyData, pke)
                if (secretKey != null) {
                    decryptAgilePackage(encPkg, keyData, secretKey, outZipFile)
                    verifyZipMagic(outZipFile)
                    return
                }
            }
            throw OfficePasswordRequiredException(wrongPassword = userPassword != null)
        }

        if (vMajor in 2..4 && vMinor == 2) {
            for (pw in candidates) {
                val aesKey = verifyAndUnlockStandardKey(pw, encInfo)
                if (aesKey != null) {
                    decryptStandardPackage(encPkg, aesKey, outZipFile)
                    verifyZipMagic(outZipFile)
                    return
                }
            }
            throw OfficePasswordRequiredException(wrongPassword = userPassword != null)
        }

        throw IllegalArgumentException("Unsupported Office encryption version ($vMajor.$vMinor).")
    }

    private fun parseAgileEncryptionInfo(encInfo: ByteArray): Pair<AgileKeyData, AgilePasswordKeyEncryptor> {
        var xmlStart = 8
        while (xmlStart < encInfo.size && encInfo[xmlStart] != '<'.code.toByte()) {
            xmlStart++
        }
        if (xmlStart >= encInfo.size) {
            throw IllegalArgumentException("Invalid Agile EncryptionInfo XML header.")
        }
        var xmlEnd = encInfo.size
        while (xmlEnd > xmlStart && encInfo[xmlEnd - 1] == 0.toByte()) {
            xmlEnd--
        }

        var keyData: AgileKeyData? = null
        var pke: AgilePasswordKeyEncryptor? = null

        ByteArrayInputStream(encInfo, xmlStart, xmlEnd - xmlStart).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "keyData" -> {
                            val blockSize = (attr(p, "blockSize")?.toIntOrNull() ?: 16).coerceIn(8, 32)
                            val keyBits = (attr(p, "keyBits")?.toIntOrNull() ?: 256).coerceIn(128, 256)
                            val cipherAlg = attr(p, "cipherAlgorithm") ?: "AES"
                            val chaining = attr(p, "cipherChaining") ?: "ChainingModeCBC"
                            val hashAlg = attr(p, "hashAlgorithm") ?: "SHA512"
                            val salt = decodeBase64(attr(p, "saltValue").orEmpty())
                            if (salt.isNotEmpty()) {
                                keyData = AgileKeyData(blockSize, keyBits, cipherAlg, chaining, hashAlg, salt)
                            }
                        }
                        "encryptedKey" -> {
                            val spinCount = (attr(p, "spinCount")?.toIntOrNull() ?: 100_000).coerceIn(0, MAX_SPIN_COUNT)
                            val blockSize = (attr(p, "blockSize")?.toIntOrNull() ?: 16).coerceIn(8, 32)
                            val keyBits = (attr(p, "keyBits")?.toIntOrNull() ?: 256).coerceIn(128, 256)
                            val hashSize = (attr(p, "hashSize")?.toIntOrNull() ?: 64).coerceIn(16, 64)
                            val cipherAlg = attr(p, "cipherAlgorithm") ?: "AES"
                            val chaining = attr(p, "cipherChaining") ?: "ChainingModeCBC"
                            val hashAlg = attr(p, "hashAlgorithm") ?: "SHA512"
                            val salt = decodeBase64(attr(p, "saltValue").orEmpty())
                            val vIn = decodeBase64(attr(p, "encryptedVerifierHashInput").orEmpty())
                            val vVal = decodeBase64(attr(p, "encryptedVerifierHashValue").orEmpty())
                            val eKey = decodeBase64(attr(p, "encryptedKeyValue").orEmpty())
                            if (salt.isNotEmpty() && vIn.isNotEmpty() && vVal.isNotEmpty() && eKey.isNotEmpty()) {
                                pke = AgilePasswordKeyEncryptor(
                                    spinCount = spinCount,
                                    blockSize = blockSize,
                                    keyBits = keyBits,
                                    hashSize = hashSize,
                                    cipherAlgorithm = cipherAlg,
                                    cipherChaining = chaining,
                                    hashAlgorithm = hashAlg,
                                    saltValue = salt,
                                    encryptedVerifierHashInput = vIn,
                                    encryptedVerifierHashValue = vVal,
                                    encryptedKeyValue = eKey,
                                )
                            }
                        }
                    }
                }
                ev = p.next()
            }
        }
        val kd = keyData ?: throw IllegalArgumentException("Missing Agile keyData header.")
        val pk = pke ?: throw IllegalArgumentException("Unsupported certificate/IRM encrypted Office file.")
        return kd to pk
    }

    private fun verifyAndUnlockAgileKey(
        password: String,
        keyData: AgileKeyData,
        pke: AgilePasswordKeyEncryptor,
    ): ByteArray? {
        val jcaHash = toJcaDigestName(pke.hashAlgorithm)
        val md = MessageDigest.getInstance(jcaHash)
        val pwBytes = password.toByteArray(Charsets.UTF_16LE)

        md.update(pke.saltValue)
        md.update(pwBytes)
        var h = md.digest()

        val iterBuf = ByteArray(4)
        for (i in 0 until pke.spinCount) {
            putLe32(iterBuf, i)
            md.reset()
            md.update(iterBuf)
            md.update(h)
            h = md.digest()
        }

        val keyLen = pke.keyBits / 8
        val iv = resizeBytes(pke.saltValue, pke.blockSize, 0x36.toByte())
        val transformation = toJcaTransformation(pke.cipherAlgorithm, pke.cipherChaining)

        val kVerIn = deriveAgileBlockKey(md, h, BLOCK_KEY_VERIFIER_HASH_INPUT, keyLen)
        val decryptedInput = aesCrypt(Cipher.DECRYPT_MODE, transformation, kVerIn, iv, pke.encryptedVerifierHashInput)

        val kVerVal = deriveAgileBlockKey(md, h, BLOCK_KEY_VERIFIER_HASH_VALUE, keyLen)
        val decryptedHash = aesCrypt(Cipher.DECRYPT_MODE, transformation, kVerVal, iv, pke.encryptedVerifierHashValue)

        md.reset()
        val computedHash = md.digest(decryptedInput)
        val cmpLen = minOf(pke.hashSize, computedHash.size, decryptedHash.size)
        if (cmpLen < 16) return null
        for (i in 0 until cmpLen) {
            if (computedHash[i] != decryptedHash[i]) return null
        }

        val kSecret = deriveAgileBlockKey(md, h, BLOCK_KEY_ENCRYPTED_KEY_VALUE, keyLen)
        val rawSecret = aesCrypt(Cipher.DECRYPT_MODE, transformation, kSecret, iv, pke.encryptedKeyValue)
        val targetSecretLen = keyData.keyBits / 8
        return if (rawSecret.size >= targetSecretLen) {
            rawSecret.copyOf(targetSecretLen)
        } else {
            resizeBytes(rawSecret, targetSecretLen, 0x36.toByte())
        }
    }

    private fun decryptAgilePackage(
        encPkg: ByteArray,
        keyData: AgileKeyData,
        secretKey: ByteArray,
        outZipFile: File,
    ) {
        val unencryptedSize = ByteBuffer.wrap(encPkg, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
        if (unencryptedSize <= 0L || unencryptedSize > MAX_ENCRYPTED_BYTES) {
            throw IllegalArgumentException("Invalid encrypted package length.")
        }

        val jcaHash = toJcaDigestName(keyData.hashAlgorithm)
        val md = MessageDigest.getInstance(jcaHash)
        val transformation = toJcaTransformation(keyData.cipherAlgorithm, keyData.cipherChaining)
        val keySpec = SecretKeySpec(secretKey, "AES")
        val cipher = Cipher.getInstance(transformation)

        val segIdxBuf = ByteArray(4)
        var pos = 8
        var written = 0L
        var segIndex = 0

        FileOutputStream(outZipFile).use { fos ->
            while (written < unencryptedSize && pos < encPkg.size) {
                val avail = encPkg.size - pos
                val segLen = minOf(4096, avail)
                val paddedLen = if (segLen % keyData.blockSize == 0) {
                    segLen
                } else {
                    ((segLen + keyData.blockSize - 1) / keyData.blockSize) * keyData.blockSize
                }
                val segIn = if (paddedLen == segLen) {
                    encPkg.copyOfRange(pos, pos + segLen)
                } else {
                    ByteArray(paddedLen).also { dst -> System.arraycopy(encPkg, pos, dst, 0, segLen) }
                }

                putLe32(segIdxBuf, segIndex)
                md.reset()
                md.update(keyData.saltValue)
                md.update(segIdxBuf)
                val iv = resizeBytes(md.digest(), keyData.blockSize, 0x36.toByte())

                cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
                val dec = cipher.doFinal(segIn)
                val toWrite = minOf(4096L, unencryptedSize - written, dec.size.toLong()).toInt()
                fos.write(dec, 0, toWrite)
                written += toWrite.toLong()
                pos += segLen
                segIndex++
            }
        }
    }

    private fun verifyAndUnlockStandardKey(password: String, encInfo: ByteArray): ByteArray? {
        if (encInfo.size < 44) return null
        val bb = ByteBuffer.wrap(encInfo).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = bb.getInt(8)
        if (headerSize < 32 || 12 + headerSize + 40 > encInfo.size) return null

        val algId = bb.getInt(12 + 8)
        val rawKeyBits = bb.getInt(12 + 16)
        val keyBits = when {
            rawKeyBits in setOf(128, 192, 256) -> rawKeyBits
            algId == 0x660F -> 192
            algId == 0x6610 -> 256
            else -> 128
        }
        val keyLen = keyBits / 8

        val vOff = 12 + headerSize
        val saltSize = bb.getInt(vOff)
        if (saltSize !in 8..32 || vOff + 4 + saltSize + 16 + 4 + 32 > encInfo.size) return null

        val salt = encInfo.copyOfRange(vOff + 4, vOff + 4 + saltSize)
        val encVerifier = encInfo.copyOfRange(vOff + 4 + saltSize, vOff + 4 + saltSize + 16)
        val verHashSize = bb.getInt(vOff + 4 + saltSize + 16).coerceIn(16, 32)
        val encVerifierHash = encInfo.copyOfRange(vOff + 4 + saltSize + 20, vOff + 4 + saltSize + 52)

        val md = MessageDigest.getInstance("SHA-1")
        md.update(salt)
        md.update(password.toByteArray(Charsets.UTF_16LE))
        var h = md.digest()

        val iterBuf = ByteArray(4)
        for (i in 0 until 50_000) {
            putLe32(iterBuf, i)
            md.reset()
            md.update(iterBuf)
            md.update(h)
            h = md.digest()
        }

        // Hfinal = SHA1(H + le32(0))
        putLe32(iterBuf, 0)
        md.reset()
        md.update(h)
        md.update(iterBuf)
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
        val x3 = ByteArray(x1.size + x2.size)
        System.arraycopy(x1, 0, x3, 0, x1.size)
        System.arraycopy(x2, 0, x3, x1.size, x2.size)
        val aesKey = x3.copyOf(keyLen)

        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"))
        val decVerifier = cipher.doFinal(encVerifier)
        val decVerHash = cipher.doFinal(encVerifierHash)

        md.reset()
        val expectedHash = md.digest(decVerifier)
        val cmpLen = minOf(verHashSize, expectedHash.size, decVerHash.size)
        for (i in 0 until cmpLen) {
            if (expectedHash[i] != decVerHash[i]) return null
        }
        return aesKey
    }

    private fun decryptStandardPackage(
        encPkg: ByteArray,
        aesKey: ByteArray,
        outZipFile: File,
    ) {
        val unencryptedSize = ByteBuffer.wrap(encPkg, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
        if (unencryptedSize <= 0L || unencryptedSize > MAX_ENCRYPTED_BYTES) {
            throw IllegalArgumentException("Invalid encrypted package length.")
        }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"))

        var pos = 8
        var written = 0L
        FileOutputStream(outZipFile).use { fos ->
            while (written < unencryptedSize && pos < encPkg.size) {
                val avail = encPkg.size - pos
                val chunk = minOf(65536, avail)
                val aligned = (chunk / 16) * 16
                if (aligned <= 0) break
                val dec = cipher.doFinal(encPkg, pos, aligned)
                val toWrite = minOf(dec.size.toLong(), unencryptedSize - written).toInt()
                if (toWrite > 0) {
                    fos.write(dec, 0, toWrite)
                    written += toWrite.toLong()
                }
                pos += aligned
            }
        }
    }

    private fun verifyZipMagic(file: File) {
        val hdr = ByteArray(4)
        val n = file.inputStream().use { it.read(hdr) }
        val isZip = n == 4 && hdr[0] == 0x50.toByte() && hdr[1] == 0x4B.toByte() &&
            hdr[2] == 0x03.toByte() && hdr[3] == 0x04.toByte()
        if (!isZip) {
            throw IllegalArgumentException("Decrypted payload is not a valid Office document.")
        }
    }

    private fun deriveAgileBlockKey(
        md: MessageDigest,
        h: ByteArray,
        blockKey: ByteArray,
        keyLen: Int,
    ): ByteArray {
        md.reset()
        md.update(h)
        md.update(blockKey)
        return resizeBytes(md.digest(), keyLen, 0x36.toByte())
    }

    private fun aesCrypt(
        mode: Int,
        transformation: String,
        key: ByteArray,
        iv: ByteArray,
        input: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance(transformation)
        cipher.init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(input)
    }

    private fun toJcaDigestName(alg: String): String =
        when (alg.uppercase(Locale.ROOT).replace("-", "")) {
            "SHA512" -> "SHA-512"
            "SHA384" -> "SHA-384"
            "SHA256" -> "SHA-256"
            "SHA1" -> "SHA-1"
            "MD5" -> "MD5"
            else -> "SHA-512"
        }

    private fun toJcaTransformation(cipherAlg: String, chaining: String): String {
        if (!cipherAlg.equals("AES", ignoreCase = true)) {
            throw IllegalArgumentException("Unsupported Office cipher algorithm: $cipherAlg")
        }
        return when {
            chaining.contains("CFB", ignoreCase = true) -> "AES/CFB/NoPadding"
            else -> "AES/CBC/NoPadding"
        }
    }

    private fun resizeBytes(src: ByteArray, targetLen: Int, padByte: Byte): ByteArray {
        if (src.size == targetLen) return src
        val out = ByteArray(targetLen) { padByte }
        System.arraycopy(src, 0, out, 0, minOf(src.size, targetLen))
        return out
    }

    private fun putLe32(dst: ByteArray, value: Int) {
        dst[0] = (value and 0xFF).toByte()
        dst[1] = ((value ushr 8) and 0xFF).toByte()
        dst[2] = ((value ushr 16) and 0xFF).toByte()
        dst[3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun attr(p: XmlPullParser, localName: String): String? {
        for (i in 0 until p.attributeCount) {
            if (p.getAttributeName(i) == localName) return p.getAttributeValue(i)
        }
        return null
    }

    internal fun decodeBase64(input: String): ByteArray {
        val out = ByteArray((input.length * 3) / 4 + 3)
        var outPos = 0
        var acc = 0
        var bits = 0
        for (ch in input) {
            val v = when (ch) {
                in 'A'..'Z' -> ch.code - 'A'.code
                in 'a'..'z' -> ch.code - 'a'.code + 26
                in '0'..'9' -> ch.code - '0'.code + 52
                '+' -> 62
                '/' -> 63
                '=' -> break
                else -> continue
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outPos++] = ((acc ushr bits) and 0xFF).toByte()
            }
        }
        return out.copyOf(outPos)
    }
}
