package stapel.runtime

import stapel.result.InternalStapelApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** FIPS 180-4 vectors, fed in every chunking: the dedup key must equal the server's hexdigest. */
@OptIn(InternalStapelApi::class)
class Sha256Test {
    private fun of(bytes: ByteArray, chunk: Int = 64 * 1024): String {
        val sha = Sha256()
        for (from in bytes.indices step chunk) sha.update(bytes, from, minOf(chunk, bytes.size - from))
        return sha.hexDigest()
    }

    @Test
    fun theStandardVectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", of(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", of("abc".encodeToByteArray()))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            of("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()),
        )
    }

    @Test
    fun aMillionAsInAnyChunkingIsOneDigest() {
        val million = ByteArray(1_000_000) { 'a'.code.toByte() }
        val expected = "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0"
        // 63 / 64 / 65 straddle the block edge; 1 byte at a time is covered by the one-byte vector below.
        for (chunk in listOf(63, 64, 65, 4096, 1_000_000)) assertEquals(expected, of(million, chunk), "chunk $chunk")
        assertEquals("ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb", of("a".encodeToByteArray(), 1))
    }

    @Test
    fun paddingEdgesAroundTheLengthField() {
        // 55, 56 and 64 bytes: the length field fits, does not fit, and a whole block.
        assertEquals("9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318", of(ByteArray(55) { 'a'.code.toByte() }))
        assertEquals("b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a", of(ByteArray(56) { 'a'.code.toByte() }))
        assertEquals("ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb", of(ByteArray(64) { 'a'.code.toByte() }))
    }

    @Test
    fun theDigestIsTakenOnce() {
        val sha = Sha256().apply { update("abc".encodeToByteArray()) }
        assertContentEquals(sha.digest(), sha.digest())
        assertFailsWith<IllegalStateException> { sha.update(ByteArray(1)) }
        assertFailsWith<IllegalArgumentException> { Sha256().update(ByteArray(4), 2, 3) }
    }
}
