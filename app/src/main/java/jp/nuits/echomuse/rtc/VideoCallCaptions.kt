package jp.nuits.echomuse.rtc

import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal sealed class CaptionUpdate {
    /** Text already shown came from the less precise source and must be discarded. */
    data object Restart : CaptionUpdate()
    data class Append(val replyId: String?, val text: String) : CaptionUpdate()
}

/**
 * Extracts Muse's reply text for one video call from the /chat/subscribe NDJSON stream.
 *
 * A video call's media carries no text, but the chat stream reports the reply twice while it is spoken:
 * - `hatch.voice.realtime_event` wraps a realtime voice event and names its call. Preferred, because replies
 *   to messages typed in the Muse app at the same time can be told apart.
 * - `delta.text_append` names no call. Used only until this call's first wrapped transcript arrives.
 *
 * The SDK does not document the wrapper. As observed on 2026-12-23, its `event_json` has the same format as the
 * /voice/realtime events; [summary] reports which kinds were seen in case that changes.
 * Not thread-safe: feed it from one coroutine.
 */
internal class VideoCallCaptions(private val callId: String) {
    companion object {
        const val MAX_LINE_BYTES = 256 * 1024
        private const val MAX_KINDS = 40
        private const val TRANSCRIPT_DELTA = "response.output_audio_transcript.delta"
        private const val TRANSCRIPT_DONE = "response.output_audio_transcript.done"
    }

    private val line = ByteArrayOutputStream()
    private var skippingLine = false
    private var latestResponseId: String? = null
    private var replyHasDeltas = false
    private var usingCallTranscript = false
    private var fallbackShown = false
    private var otherCallEvents = 0
    private val kinds = LinkedHashMap<String, Int>()

    /** Forgets a partial line, for a new subscription. */
    fun resetStream() {
        line.reset()
        skippingLine = false
    }

    fun feed(chunk: ByteArray): List<CaptionUpdate> {
        val updates = ArrayList<CaptionUpdate>()
        for (b in chunk) {
            if (b == '\n'.code.toByte()) {
                if (!skippingLine && line.size() > 0) onLine(line.toByteArray(), updates)
                resetStream()
            } else if (!skippingLine) {
                if (line.size() >= MAX_LINE_BYTES) {
                    line.reset()
                    skippingLine = true
                } else {
                    line.write(b.toInt())
                }
            }
        }
        return updates
    }

    /** Event kinds and counts only, never message text or ids. */
    fun summary(): String {
        val source = when {
            usingCallTranscript -> "realtime_event"
            fallbackShown -> "text_append"
            else -> "none"
        }
        return "source=$source otherCallEvents=$otherCallEvents kinds=$kinds"
    }

    private fun onLine(raw: ByteArray, updates: MutableList<CaptionUpdate>) {
        val event = parse(String(raw, Charsets.UTF_8)) ?: return
        if (event.optString("type") != "event") return
        val payload = event.optJSONObject("payload") ?: return
        when (event.optString("event")) {
            "hatch.voice.realtime_event" -> onRealtimeEvent(payload, updates)
            "delta.text_append" -> {
                if (usingCallTranscript) return
                val text = payload.optString("text")
                if (text.isEmpty()) return
                fallbackShown = true
                updates.add(CaptionUpdate.Append(id(payload, "message_id"), text))
            }
        }
    }

    private fun onRealtimeEvent(payload: JSONObject, updates: MutableList<CaptionUpdate>) {
        if (payload.optString("call_id") != callId) {
            otherCallEvents += 1
            return
        }
        val inner = when (val v = payload.opt("event_json")) {
            is JSONObject -> v
            is String -> parse(v)
            else -> null
        }
        val kind = inner?.optString("type").orEmpty().take(60).ifEmpty { "unparsed" }
        if (kind in kinds || kinds.size < MAX_KINDS) kinds[kind] = (kinds[kind] ?: 0) + 1
        if (inner == null) return

        when (kind) {
            "response.created" -> {
                latestResponseId = inner.optJSONObject("response")?.let { id(it, "id") }
                replyHasDeltas = false
            }
            TRANSCRIPT_DELTA -> {
                addCallTranscript(inner, inner.optString("delta"), updates)
                replyHasDeltas = true
            }
            TRANSCRIPT_DONE -> {
                if (!replyHasDeltas) addCallTranscript(inner, inner.optString("transcript"), updates)
                replyHasDeltas = false
            }
        }
    }

    private fun addCallTranscript(inner: JSONObject, text: String, updates: MutableList<CaptionUpdate>) {
        if (text.isEmpty()) return
        if (!usingCallTranscript) {
            usingCallTranscript = true
            if (fallbackShown) updates.add(CaptionUpdate.Restart)
        }
        updates.add(CaptionUpdate.Append(id(inner, "response_id") ?: latestResponseId, text))
    }

    private fun id(json: JSONObject, key: String): String? = (json.opt(key) as? String)?.ifEmpty { null }

    private fun parse(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (_: Exception) {
        null
    }
}
