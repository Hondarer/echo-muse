package jp.nuits.echomuse.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class StereoSoundTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { folder.newFile() }

    /** 24 samples are 1 ms. */
    private fun pcm(ms: Int, value: Int): ByteArray =
        ByteBuffer.allocate(ms * 48).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(ms * 24) { putShort(value.toShort()) } }.array()

    /** Left and right at [ms]. */
    private fun at(ms: Int): List<Int> = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).let {
        listOf(it.getShort(44 + ms * 96).toInt(), it.getShort(46 + ms * 96).toInt())
    }

    private fun record(endMs: Long, maxMs: Long = 10_000, sounds: (StereoSound) -> Unit) =
        StereoSound(file, 1_000, maxMs).use { sounds(it); it.finish(endMs) }

    @Test fun `The microphone is on the left and the app on the right`() {
        val length = record(1_500) {
            it.hear(pcm(100, 11), 1_100)
            it.play("voice", pcm(100, -22), 1_150)
        }
        assertEquals(500, length)
        assertEquals(44 + 500 * 96, file.length().toInt())
        assertEquals(listOf(0, 0), at(99))
        assertEquals(listOf(11, 0), at(100))
        assertEquals(listOf(11, -22), at(150))
        assertEquals(listOf(0, -22), at(249))
        assertEquals(listOf(0, 0), at(250))
        val header = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, header.getShort(22).toInt())
        assertEquals(24_000, header.getInt(24))
        assertEquals(500 * 96, header.getInt(40))
    }

    @Test fun `Sounds of the app are mixed, without an overflow`() {
        record(1_500) {
            it.play("voice", pcm(100, 30_000), 1_000)
            it.play("chime", pcm(50, 10_000), 1_050)
            it.settle(1_200)
        }
        assertEquals(30_000, at(49)[1])
        assertEquals(32_767, at(50)[1])
    }

    @Test fun `Sound that goes on is joined, and a pause is kept`() {
        record(2_000) {
            it.hear(pcm(40, 1), 1_000)
            it.hear(pcm(40, 2), 1_055)
            it.hear(pcm(40, 3), 1_300)
        }
        assertEquals(1, at(39)[0])
        assertEquals(2, at(40)[0])
        assertEquals(0, at(299)[0])
        assertEquals(3, at(300)[0])
    }

    @Test fun `What was cut is not recorded`() {
        record(1_500) {
            it.play("voice", pcm(100, 5), 1_000)
            it.play("voice", pcm(100, 6), 1_100)
            it.play("chime", pcm(200, 7), 1_000)
            it.cut("voice", 1_050)
        }
        assertEquals(12, at(49)[1])
        assertEquals(7, at(50)[1])
        assertEquals(7, at(150)[1])
    }

    @Test fun `Nothing is recorded before the start or after the longest time`() {
        val length = record(9_000, maxMs = 200) {
            it.hear(pcm(100, 8), 950)
            it.hear(pcm(100, 9), 1_170)
        }
        assertEquals(200, length)
        assertEquals(8, at(0)[0])
        assertEquals(9, at(199)[0])
        assertEquals(44 + 200 * 96, file.length().toInt())
    }

    @Test fun `Other formats become one channel at 24 kHz`() {
        val stereo = ByteBuffer.allocate(480 * 4).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(480) { putShort(100).putShort(300) } }.array()
        assertArrayEquals(pcm(10, 200), StereoSound.convert(stereo, 48_000, 2))
        assertEquals(480, StereoSound.convert(pcm(10, 1).copyOf(441 * 2), 44_100, 1).size)
    }
}
