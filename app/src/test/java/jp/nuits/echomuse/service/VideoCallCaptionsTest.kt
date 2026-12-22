package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCallCaptionsTest {
    private val captions = VideoCallCaptions("call-1")

    private fun event(name: String, payload: JSONObject) =
        JSONObject().put("type", "event").put("event", name).put("payload", payload)

    private fun realtime(inner: Any, callId: String = "call-1") =
        event("hatch.voice.realtime_event", JSONObject().put("call_id", callId).put("event_json", inner))

    private fun delta(text: String) =
        JSONObject().put("type", "response.output_audio_transcript.delta").put("delta", text).toString()

    private fun done(text: String) =
        JSONObject().put("type", "response.output_audio_transcript.done").put("transcript", text).toString()

    private fun created(id: String) =
        JSONObject().put("type", "response.created").put("response", JSONObject().put("id", id)).toString()

    private fun textAppend(id: String, text: String) =
        event("delta.text_append", JSONObject().put("message_id", id).put("text", text))

    @Test
    fun callTranscriptIsPreferredAndNotDuplicated() {
        assertTrue(captions.accept(realtime(created("r1"))).isEmpty())
        assertEquals(listOf(CaptionUpdate.Append("r1", "こん")), captions.accept(realtime(delta("こん"))))
        assertTrue(captions.accept(textAppend("m1", "こん")).isEmpty())
        assertEquals(listOf(CaptionUpdate.Append("r1", "にちは")), captions.accept(realtime(JSONObject(delta("にちは")))))
        assertTrue(captions.accept(realtime(done("こんにちは"))).isEmpty())
        captions.accept(realtime(created("r2")))
        assertEquals(listOf(CaptionUpdate.Append("r2", "次")), captions.accept(realtime(delta("次"))))
    }

    @Test
    fun doneSuppliesTheTextWhenThereWereNoDeltas() {
        captions.accept(realtime(created("r1")))
        assertEquals(listOf(CaptionUpdate.Append("r1", "はい")), captions.accept(realtime(done("はい"))))
    }

    @Test
    fun textAppendIsUsedUntilTheCallTranscriptArrives() {
        assertEquals(listOf(CaptionUpdate.Append("m1", "はい")), captions.accept(textAppend("m1", "はい")))
        assertEquals(
            listOf(CaptionUpdate.Restart, CaptionUpdate.Append(null, "はい")),
            captions.accept(realtime(delta("はい"))),
        )
        assertTrue(captions.accept(textAppend("m1", "。")).isEmpty())
    }

    @Test
    fun otherCallsAndMalformedEventsAreIgnored() {
        assertTrue(captions.accept(realtime(delta("別の通話"), callId = "call-2")).isEmpty())
        assertTrue(captions.accept(JSONObject().put("type", "event")).isEmpty())
        assertTrue(captions.accept(realtime("{oops")).isEmpty())
        assertEquals(1, captions.accept(realtime(delta("続き"))).size)
    }

    @Test
    fun summaryNamesKindsButNeverText() {
        captions.accept(realtime(delta("秘密")))
        val summary = captions.summary()
        assertTrue(summary.contains("source=realtime_event"))
        assertTrue(summary.contains("response.output_audio_transcript.delta=1"))
        assertFalse(summary.contains("秘密"))
    }
}
