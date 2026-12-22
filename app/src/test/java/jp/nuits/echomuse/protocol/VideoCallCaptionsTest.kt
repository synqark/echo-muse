package jp.nuits.echomuse.protocol

import jp.nuits.echomuse.rtc.CaptionUpdate
import jp.nuits.echomuse.rtc.VideoCallCaptions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCallCaptionsTest {
    private val captions = VideoCallCaptions("call-1")

    private fun line(event: String, payload: JSONObject): ByteArray =
        (JSONObject().put("type", "event").put("event", event).put("payload", payload).toString() + "\n")
            .toByteArray(Charsets.UTF_8)

    private fun realtime(inner: JSONObject, callId: String = "call-1", asString: Boolean = true) = line(
        "hatch.voice.realtime_event",
        JSONObject().put("call_id", callId).put("event_json", if (asString) inner.toString() else inner),
    )

    private fun delta(text: String) =
        JSONObject().put("type", "response.output_audio_transcript.delta").put("delta", text)

    private fun done(text: String) =
        JSONObject().put("type", "response.output_audio_transcript.done").put("transcript", text)

    private fun created(id: String) =
        JSONObject().put("type", "response.created").put("response", JSONObject().put("id", id))

    private fun textAppend(id: String, text: String) =
        line("delta.text_append", JSONObject().put("message_id", id).put("text", text))

    @Test
    fun callTranscriptIsPreferredAndNotDuplicatedByTextAppend() {
        assertTrue(captions.feed(realtime(created("r1"))).isEmpty())
        assertEquals(listOf(CaptionUpdate.Append("r1", "こん")), captions.feed(realtime(delta("こん"))))
        assertTrue(captions.feed(textAppend("m1", "こん")).isEmpty())
        assertEquals(
            listOf(CaptionUpdate.Append("r1", "にちは")),
            captions.feed(realtime(delta("にちは"), asString = false)),
        )
        assertTrue(captions.feed(realtime(done("こんにちは"))).isEmpty())
    }

    @Test
    fun doneSuppliesTheTextWhenThereWereNoDeltas() {
        captions.feed(realtime(created("r1")))
        assertEquals(listOf(CaptionUpdate.Append("r1", "はい")), captions.feed(realtime(done("はい"))))
    }

    @Test
    fun textAppendIsUsedUntilTheCallTranscriptArrives() {
        assertEquals(listOf(CaptionUpdate.Append("m1", "はい")), captions.feed(textAppend("m1", "はい")))
        assertEquals(
            listOf(CaptionUpdate.Restart, CaptionUpdate.Append(null, "はい")),
            captions.feed(realtime(delta("はい"))),
        )
        assertTrue(captions.feed(textAppend("m1", "。")).isEmpty())
    }

    @Test
    fun otherCallsAndMalformedInputAreIgnored() {
        assertTrue(captions.feed(realtime(delta("別の通話"), callId = "call-2")).isEmpty())
        assertTrue(captions.feed("not json\n\n{\"type\":\"event\"}\n".toByteArray()).isEmpty())
        val broken = JSONObject().put("call_id", "call-1").put("event_json", "{oops")
        assertTrue(captions.feed(line("hatch.voice.realtime_event", broken)).isEmpty())
        assertEquals(1, captions.feed(realtime(delta("続き"))).size)
    }

    @Test
    fun multibyteTextSplitAcrossChunksIsReassembled() {
        val updates = realtime(delta("日本語")).flatMap { captions.feed(byteArrayOf(it)) }
        assertEquals(listOf(CaptionUpdate.Append(null, "日本語")), updates)
    }

    @Test
    fun oversizedLineIsSkippedAndTheNextOneStillWorks() {
        captions.feed(ByteArray(VideoCallCaptions.MAX_LINE_BYTES + 10) { 'x'.code.toByte() })
        assertTrue(captions.feed("tail\n".toByteArray()).isEmpty())
        assertEquals(1, captions.feed(realtime(delta("ok"))).size)
    }

    @Test
    fun summaryNamesKindsButNeverText() {
        captions.feed(realtime(delta("秘密")))
        val summary = captions.summary()
        assertTrue(summary.contains("response.output_audio_transcript.delta=1"))
        assertTrue(summary.contains("source=realtime_event"))
        assertFalse(summary.contains("秘密"))
    }
}
