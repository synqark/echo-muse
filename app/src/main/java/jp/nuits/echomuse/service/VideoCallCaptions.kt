package jp.nuits.echomuse.service

import org.json.JSONException
import org.json.JSONObject

internal sealed class CaptionUpdate {
    /** Text already shown came from the less precise source and must be discarded. */
    data object Restart : CaptionUpdate()
    data class Append(val replyId: String?, val text: String) : CaptionUpdate()
}

/**
 * Extracts Muse's reply text for one video call from /chat/subscribe events.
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
    private var latestResponseId: String? = null
    private var replyHasDeltas = false
    private var usingCallTranscript = false
    private var fallbackShown = false
    private var otherCallEvents = 0
    private val kinds = LinkedHashMap<String, Int>()

    fun accept(event: JSONObject): List<CaptionUpdate> {
        val payload = event.optJSONObject("payload") ?: return emptyList()
        return when (event.optString("event")) {
            "hatch.voice.realtime_event" -> onRealtimeEvent(payload)
            "delta.text_append" -> {
                val text = payload.optString("text")
                if (usingCallTranscript || text.isEmpty()) return emptyList()
                fallbackShown = true
                listOf(CaptionUpdate.Append(id(payload, "message_id"), text))
            }
            else -> emptyList()
        }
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

    private fun onRealtimeEvent(payload: JSONObject): List<CaptionUpdate> {
        if (payload.optString("call_id") != callId) {
            otherCallEvents += 1
            return emptyList()
        }
        val inner = when (val v = payload.opt("event_json")) {
            is JSONObject -> v
            is String -> try {
                JSONObject(v)
            } catch (_: JSONException) {
                null
            }
            else -> null
        }
        val kind = inner?.optString("type").orEmpty().take(60).ifEmpty { "unparsed" }
        if (kind in kinds || kinds.size < MAX_KINDS) kinds[kind] = (kinds[kind] ?: 0) + 1
        if (inner == null) return emptyList()

        when (kind) {
            "response.created" -> {
                latestResponseId = inner.optJSONObject("response")?.let { id(it, "id") }
                replyHasDeltas = false
            }
            "response.output_audio_transcript.delta" -> {
                replyHasDeltas = true
                return callTranscript(inner, inner.optString("delta"))
            }
            "response.output_audio_transcript.done" -> {
                val hadDeltas = replyHasDeltas
                replyHasDeltas = false
                if (!hadDeltas) return callTranscript(inner, inner.optString("transcript"))
            }
        }
        return emptyList()
    }

    private fun callTranscript(inner: JSONObject, text: String): List<CaptionUpdate> {
        if (text.isEmpty()) return emptyList()
        val append = CaptionUpdate.Append(id(inner, "response_id") ?: latestResponseId, text)
        val restart = !usingCallTranscript && fallbackShown
        usingCallTranscript = true
        return if (restart) listOf(CaptionUpdate.Restart, append) else listOf(append)
    }

    private fun id(json: JSONObject, key: String): String? = (json.opt(key) as? String)?.ifEmpty { null }

    private companion object {
        const val MAX_KINDS = 40
    }
}
