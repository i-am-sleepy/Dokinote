package app.dokinote.office.slides

import org.json.JSONArray
import org.json.JSONObject

/** One slide as LibreOffice describes it (getPresentationInfo). [raw] keeps everything, including the animation timeline. */
class LoSlide(
    val hash: String,
    val index: Int,
    val hidden: Boolean,
    val notes: String,
    val transitionType: String?,
    val transitionSubtype: String?,
    val transitionReverse: Boolean,
    val transitionMs: Int?,
    val nextSlideMs: Int?,
    val hasAnimations: Boolean,
    val videos: Int,
    val raw: JSONObject,
)

class LoPresentation(val slides: List<LoSlide>, val raw: JSONObject)

/** Reads the engine's presentation info (Android's org.json; the engine sends plain JSON). */
object LoInfo {
    fun parse(json: String): LoPresentation? = try {
        val root = JSONObject(json)
        val arr: JSONArray = root.optJSONArray("slides") ?: JSONArray()
        val slides = ArrayList<LoSlide>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            slides.add(
                LoSlide(
                    hash = s.optString("hash"),
                    index = s.optInt("index", i),
                    hidden = s.optBoolean("hidden", false),
                    notes = s.optString("notes"),
                    transitionType = s.optString("transitionType").takeIf { it.isNotEmpty() },
                    transitionSubtype = s.optString("transitionSubtype").takeIf { it.isNotEmpty() },
                    transitionReverse = s.optBoolean("transitionDirection", false),
                    transitionMs = if (s.has("transitionDuration")) s.optDouble("transitionDuration").toInt() else null,
                    nextSlideMs = if (s.has("nextSlideDuration")) s.optDouble("nextSlideDuration").toInt() else null,
                    hasAnimations = s.has("animations"),
                    videos = s.optJSONArray("videos")?.length() ?: 0,
                    raw = s,
                ),
            )
        }
        LoPresentation(slides, root)
    } catch (_: Exception) {
        null
    }

    /** What the viewer needs from the engine's data when the file itself cannot be read (.ppt, .odp). */
    fun toMeta(p: LoPresentation): List<SlideMeta> = p.slides.map { s ->
        SlideMeta(
            title = "", hidden = s.hidden, notes = s.notes,
            transition = transition(s.transitionType, s.transitionSubtype, s.transitionMs),
            advanceAfterMs = s.nextSlideMs?.takeIf { it > 0 },
        )
    }

    fun summary(p: LoPresentation): String {
        val trans = p.slides.count { it.transitionType != null }
        val anim = p.slides.count { it.hasAnimations }
        val clips = p.slides.sumOf { it.videos }
        return "Engine slide data: ${p.slides.size} slides · $trans with a transition · $anim with animations · $clips clips"
    }

    /** LibreOffice's transition names, drawn as well as the flat-picture player can; the rest as a fade. */
    private fun transition(type: String?, subtype: String?, ms: Int?): SlideTransition? {
        type ?: return null
        val dur = (if (ms != null && ms > 0) ms else 700).coerceIn(250, 2000)
        val s = subtype.orEmpty()
        val dir: Pair<Int, Int> = when {
            s.contains("FromLeft") || s == "LeftToRight" -> 1 to 0
            s.contains("FromRight") || s == "RightToLeft" -> -1 to 0
            s.contains("FromTop") || s == "TopToBottom" -> 0 to 1
            s.contains("FromBottom") || s == "BottomToTop" -> 0 to -1
            else -> -1 to 0
        }
        return when (type) {
            "Fade" -> SlideTransition(SlideTransition.Kind.FADE, durationMs = dur, name = type)
            "PushWipe" -> SlideTransition(SlideTransition.Kind.PUSH, dir.first, dir.second, durationMs = dur, name = type)
            "SlideWipe" -> SlideTransition(SlideTransition.Kind.COVER, dir.first, dir.second, durationMs = dur, name = type)
            "BarWipe" -> SlideTransition(SlideTransition.Kind.WIPE, dir.first, dir.second, durationMs = dur, name = type)
            "BarnDoorWipe" -> SlideTransition(
                SlideTransition.Kind.SPLIT, horizontal = s != "Vertical", outwards = !s.contains("In"), durationMs = dur, name = type,
            )
            "Zoom" -> SlideTransition(SlideTransition.Kind.ZOOM, outwards = false, durationMs = dur, name = type)
            else -> SlideTransition(SlideTransition.Kind.FADE, durationMs = dur, name = type, approximated = true)
        }
    }
}
