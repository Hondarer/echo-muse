package jp.nuits.echomuse.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CallProbeTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun keepsTheSoundOfOneCallOnlyWhenAsked() {
        assertNull(CallProbe.wanted(files.root))
        val folder = File(files.root, "call-probe")
        File(folder, "next").mkdirs()
        val probe = CallProbe.wanted(files.root)!!
        assertNull("only for one call", CallProbe.wanted(files.root))
        val pipe = probe.listen(object : CallPipe {
            override fun read() = shortArrayOf(1, -2)
            override fun write(samples: ShortArray) = Unit
            override fun close() = Unit
        })
        assertArrayEquals(shortArrayOf(1, -2), pipe.read())
        probe.went(shortArrayOf(5, 6, 7), 2)
        probe.save()
        assertArrayEquals(byteArrayOf(1, 0, -2, -1), File(folder, "came-16k.raw").readBytes())
        assertArrayEquals(byteArrayOf(5, 0, 6, 0), File(folder, "went-48k.raw").readBytes())
        assertEquals(3, File(folder, "times.csv").readLines().size)
    }
}
