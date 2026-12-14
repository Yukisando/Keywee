package fr.coldsnap.keywee

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The PC link protocol, same as Keywee for Windows (Link.cs, Pairing.cs, PhoneHub.cs). The labels still say
 * ShareKM on purpose: they are part of the key schedule, and PCs on ShareKM 1.x use the same ones.
 */
object Protocol {
    const val M_MOVE = 1; const val M_BUTTON = 2; const val M_WHEEL = 3; const val M_KEY = 4; const val M_CLIP = 5
    const val M_HELLO = 8; const val M_AUTH = 9; const val M_IMAGE = 10; const val M_TEXT = 11; const val M_NAME = 12
    const val M_PING = 13; const val M_LATEST = 14
    const val VERSION = 2
    const val HELLO_SIZE = 1 + 4 + 1 + 32 + 16
    const val MAX_FRAME = 32 * 1024 * 1024
    const val PHONE_PORT_OFFSET = 2
    const val DEFAULT_PC_PORT = 24800
    const val DISCOVERY_PORT = 24801
    private val MAGIC = "SKM2".toByteArray()
    private val SALT = "ShareKM pairing v1".toByteArray()
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    /** Pairing.Normalize: a generated XXXX-XXXX-XXXX-XXXX code is accepted in any case, with spaces or dashes. */
    fun normalize(passphrase: String): String {
        val p = Normalizer.normalize(passphrase.trim(), Normalizer.Form.NFC)
        val compact = p.filter { it != ' ' && it != '-' }.uppercase()
        if (compact.length == 16 && compact.all { ALPHABET.contains(it) } && p.length <= 19)
            return compact.chunked(4).joinToString("-")
        return p
    }

    /** Pairing.DeriveMaster: PBKDF2-SHA256, 600 000 rounds. Slow on purpose (about a second): call off the UI thread. */
    fun deriveMaster(normalized: String): ByteArray {
        val spec = PBEKeySpec(normalized.toCharArray(), SALT, 600_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** HKDF-SHA256 for a 32-byte output (one block). */
    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: String): ByteArray {
        val prk = hmac(salt, ikm)
        return hmac(prk, info.toByteArray(), byteArrayOf(1))
    }

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    class Session(txKey: ByteArray, rxKey: ByteArray) {
        private val tx = SecretKeySpec(txKey, "AES")
        private val rx = SecretKeySpec(rxKey, "AES")
        private var txCounter = 0L
        private var rxCounter = 0L

        private fun nonce(counter: Long) = ByteArray(12).also { for (i in 0 until 8) it[4 + i] = (counter ushr (56 - 8 * i)).toByte() }

        /** Wire frame: int32 length (little-endian) | uint64 counter (big-endian) | ciphertext | 16-byte tag. */
        @Synchronized
        fun seal(plain: ByteArray): ByteArray {
            val n = nonce(txCounter++)
            val ctr = n.copyOfRange(4, 12)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, tx, GCMParameterSpec(128, n))
            c.updateAAD(ctr)
            val ct = c.doFinal(plain)
            val body = ctr + ct
            return le32(body.size) + body
        }

        /** body = frame without its length. Throws when the counter is not the next one or the tag fails. */
        fun open(body: ByteArray): ByteArray {
            require(body.size >= 8 + 16 + 1) { "short frame" }
            val ctr = body.copyOfRange(0, 8)
            val n = nonce(rxCounter)
            require(ctr.contentEquals(n.copyOfRange(4, 12))) { "unexpected counter" }
            rxCounter++
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, rx, GCMParameterSpec(128, n))
            c.updateAAD(ctr)
            return c.doFinal(body, 8, body.size - 8)
        }
    }

    class HandshakeException(message: String) : Exception(message)

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    fun readLe32(input: DataInputStream): Int {
        val b = ByteArray(4)
        input.readFully(b)
        return (b[0].toInt() and 0xff) or ((b[1].toInt() and 0xff) shl 8) or ((b[2].toInt() and 0xff) shl 16) or ((b[3].toInt() and 0xff) shl 24)
    }

    private fun readSmallFrame(input: DataInputStream): ByteArray {
        val len = readLe32(input)
        if (len < 1 || len > 128) throw HandshakeException("Not a Keywee PC")
        return ByteArray(len).also { input.readFully(it) }
    }

    /**
     * Link.Authenticate as the dialer: both send HELLO, keys = HKDF(master, salt = dialer nonce || listener nonce),
     * we prove the passphrase first (AUTH), then check the PC's AUTH.
     */
    fun handshake(input: DataInputStream, output: OutputStream, master: ByteArray, id: ByteArray): Session {
        val nonce = ByteArray(32).also { random.nextBytes(it) }
        val mine = byteArrayOf(M_HELLO.toByte()) + MAGIC + byteArrayOf(VERSION.toByte()) + nonce + id
        output.write(le32(mine.size) + mine)
        output.flush()
        val theirs = readSmallFrame(input)
        if (theirs.size != HELLO_SIZE || theirs[0].toInt() != M_HELLO || !theirs.copyOfRange(1, 5).contentEquals(MAGIC))
            throw HandshakeException("Not a Keywee PC")
        if (theirs[5].toInt() != VERSION) throw HandshakeException(if (theirs[5] < VERSION) "The PC runs an old ShareKM: update it" else "Update Keywee on the phone")
        val salt = mine.copyOfRange(6, 38) + theirs.copyOfRange(6, 38)
        val dl = hkdf(master, salt, "ShareKM v2 key dialer->listener")
        val ld = hkdf(master, salt, "ShareKM v2 key listener->dialer")
        val auth = hkdf(master, salt, "ShareKM v2 auth")
        val transcript = mine + theirs
        val tagD = hmac(auth, "ShareKM v2 dialer".toByteArray(), transcript)
        val tagL = hmac(auth, "ShareKM v2 listener".toByteArray(), transcript)
        val authFrame = byteArrayOf(M_AUTH.toByte()) + tagD
        output.write(le32(authFrame.size) + authFrame)
        output.flush()
        val reply = try { readSmallFrame(input) } catch (e: java.io.EOFException) { throw HandshakeException("Wrong passphrase") }
        if (reply.size != 33 || reply[0].toInt() != M_AUTH || !MessageDigest.isEqual(reply.copyOfRange(1, 33), tagL))
            throw HandshakeException("Wrong passphrase")
        return Session(dl, ld)
    }

    /** Builds a plaintext message: type byte, then little-endian fields like .NET's BinaryWriter. */
    class Msg(type: Int) {
        private val out = ByteArrayOutputStream().apply { write(type) }
        fun i32(v: Int) = apply { out.write(le32(v)) }
        fun u16(v: Int) = apply { out.write(v and 0xff); out.write((v shr 8) and 0xff) }
        fun u8(v: Int) = apply { out.write(v) }
        fun bool(v: Boolean) = apply { out.write(if (v) 1 else 0) }
        fun raw(b: ByteArray) = apply { out.write(b) }
        fun str(s: String) = apply {
            val d = s.toByteArray(Charsets.UTF_8)
            var n = d.size
            while (true) {
                val c = n and 0x7f
                n = n ushr 7
                out.write(if (n != 0) c or 0x80 else c)
                if (n == 0) break
            }
            out.write(d)
        }
        fun bytes(): ByteArray = out.toByteArray()
    }

    /** Reads a .NET BinaryWriter string starting at [start]. */
    fun le32At(b: ByteArray, i: Int): Int =
        (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8) or ((b[i + 2].toInt() and 0xff) shl 16) or (b[i + 3].toInt() shl 24)

    fun readStr(b: ByteArray, start: Int): String {
        var n = 0; var shift = 0; var i = start
        while (true) {
            val c = b[i++].toInt() and 0xff
            n = n or ((c and 0x7f) shl shift)
            shift += 7
            if (c < 0x80) break
        }
        return String(b, i, n, Charsets.UTF_8)
    }
}
