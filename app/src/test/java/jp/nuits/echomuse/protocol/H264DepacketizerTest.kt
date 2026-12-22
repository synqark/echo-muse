package jp.nuits.echomuse.protocol

import jp.nuits.echomuse.rtc.H264Depacketizer
import jp.nuits.echomuse.rtc.RtpPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class H264DepacketizerTest {
    /** One single-NAL access unit; [id] identifies it in the output. */
    private fun frame(seq: Int, id: Int, idr: Boolean = false) = RtpPacket(
        payloadType = 127,
        marker = true,
        seq = seq and 0xFFFF,
        timestamp = 0L,
        ssrc = 201L,
        payload = byteArrayOf(if (idr) 0x65 else 0x41, id.toByte()),
    )

    private fun H264Depacketizer.ids(packet: RtpPacket) = push(packet).map { it.last().toInt() }

    @Test
    fun reorderedPacketsYieldEveryUnitInOrderWithoutNeedingKeyframe() {
        val d = H264Depacketizer()
        assertEquals(listOf(0), d.ids(frame(0xFFFE, 0, idr = true)))
        assertTrue(d.ids(frame(0x10000, 2)).isEmpty())
        assertTrue(d.ids(frame(0x10001, 3)).isEmpty())
        assertEquals(listOf(1, 2, 3), d.ids(frame(0xFFFF, 1)))
        assertFalse(d.needsKeyframe)
        assertEquals(0, d.lostGaps)
    }

    @Test
    fun fillingOneGapKeepsWaitingForTheNext() {
        val d = H264Depacketizer()
        d.push(frame(0, 0, idr = true))
        d.push(frame(2, 2))
        d.push(frame(4, 4))
        assertEquals(listOf(1, 2), d.ids(frame(1, 1)))
        assertEquals(listOf(3, 4), d.ids(frame(3, 3)))
        assertFalse(d.needsKeyframe)
        assertEquals(0, d.lostGaps)
    }

    @Test
    fun lateAndDuplicatePacketsAreIgnored() {
        val d = H264Depacketizer()
        d.push(frame(10, 0, idr = true))
        d.push(frame(11, 1))
        assertTrue(d.push(frame(11, 1)).isEmpty())
        assertTrue(d.push(frame(9, 9)).isEmpty())
        assertFalse(d.needsKeyframe)
        assertEquals(listOf(2), d.ids(frame(12, 2)))
    }

    @Test
    fun multipleLossesDoNotStallAndRecoverAtNextKeyframe() {
        val d = H264Depacketizer()
        d.push(frame(0, 0, idr = true))
        for (seq in 2..80) if (seq != 5 && seq != 9) d.push(frame(seq, seq))
        assertTrue(d.needsKeyframe)
        assertEquals(3, d.lostGaps)
        assertEquals(listOf(81), d.ids(frame(81, 81, idr = true)))
        assertFalse(d.needsKeyframe)
    }

    @Test
    fun burstLossLongerThanWindowResynchronizes() {
        val d = H264Depacketizer()
        d.push(frame(0, 0, idr = true))
        d.push(frame(500, 1))
        assertTrue(d.needsKeyframe)
        assertEquals(listOf(2), d.ids(frame(501, 2, idr = true)))
    }
}
