package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.novum.tv.model.PlaybackPlan
import java.lang.ref.WeakReference
import java.text.Normalizer
import java.util.Locale

/**
 * One-shot track handoff for an engine replacement. This is deliberately separate from
 * persisted item preferences: native engines can rename tracks and assign different IDs.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class EngineTrackContinuity {
    private var snapshot: Snapshot? = null
    private var capturedPlayer: WeakReference<Player>? = null
    private var managedPlayer: WeakReference<Player>? = null
    private val appliedTypes = mutableSetOf<Int>()

    fun capture(player: Player) {
        val plan = player.activePlaybackPlan()
        if (plan == null) {
            clear()
            return
        }
        val source = Source.of(plan)
        val audio = player.currentTracks.targets(C.TRACK_TYPE_AUDIO)
        val text = player.currentTracks.targets(C.TRACK_TYPE_TEXT)
        val textDisabled = C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes ||
            (text.isNotEmpty() && text.none { it.selected })
        // An intermediate empty track event must not erase an earlier usable handoff.
        if (audio.isEmpty() && text.isEmpty() && !textDisabled) {
            if (snapshot?.source?.matches(source) != true) clear()
            capturedPlayer = WeakReference(player)
            return
        }
        snapshot = Snapshot(
            source,
            audio.firstOrNull { it.selected }?.reference(),
            text.firstOrNull { it.selected }?.reference(),
            textDisabled,
        )
        capturedPlayer = WeakReference(player)
        managedPlayer = null
        appliedTypes.clear()
    }

    /**
     * True while this player owns the handoff, including waiting for a later track event.
     * Once applied, subsequent calls only suppress old persisted defaults; they never undo
     * a manual selection. The caller should capture again only before replacing the player.
     */
    fun restore(player: Player): Boolean {
        val saved = snapshot ?: return false
        if (capturedPlayer?.get() === player) return false
        val plan = player.activePlaybackPlan() ?: return false
        if (!saved.source.matches(Source.of(plan))) {
            clear()
            return false
        }
        if (managedPlayer?.get() !== player) {
            managedPlayer = WeakReference(player)
            appliedTypes.clear()
        }
        var builder = player.trackSelectionParameters.buildUpon()
        var changed = false
        for ((type, ref) in listOf(C.TRACK_TYPE_AUDIO to saved.audio, C.TRACK_TYPE_TEXT to saved.text)) {
            if (type in appliedTypes) continue
            if (type == C.TRACK_TYPE_TEXT && saved.textDisabled) {
                // Mark before the setter: some players synchronously dispatch onTracksChanged.
                appliedTypes += type
                builder = builder.clearOverridesOfType(type).setTrackTypeDisabled(type, true)
                changed = true
                continue
            }
            if (ref == null) {
                appliedTypes += type
                continue
            }
            val tracks = player.currentTracks.targets(type)
            if (tracks.isEmpty()) continue
            val supported = tracks.filter { it.supported }
            val semantic = supported.map { it to it.semanticScore(ref) }.filter { it.second > 0 }
            val bestScore = semantic.maxOfOrNull { it.second }
            val best = semantic.filter { it.second == bestScore }.singleOrNull()?.first
            val target = best ?: supported.firstOrNull { it.ordinal == ref.ordinal } ?: continue
            appliedTypes += type
            builder = builder.clearOverridesOfType(type)
                .setTrackTypeDisabled(type, false)
                .setOverrideForType(TrackSelectionOverride(target.group.mediaTrackGroup, target.index))
            changed = true
        }
        if (changed) player.trackSelectionParameters = builder.build()
        return true
    }

    private fun clear() {
        snapshot = null
        capturedPlayer = null
        managedPlayer = null
        appliedTypes.clear()
    }

    private data class Source(val id: String?, val url: String, val account: String?) {
        fun matches(other: Source): Boolean = account == other.account &&
            if (id != null && other.id != null) id == other.id else url == other.url

        companion object {
            fun of(plan: PlaybackPlan) = Source(plan.mediaSourceId?.takeIf { it.isNotBlank() }, plan.url, plan.accountNamespace)
        }
    }

    private data class Snapshot(val source: Source, val audio: Reference?, val text: Reference?, val textDisabled: Boolean)
    private data class Reference(val label: String, val language: String, val channels: Int?, val ordinal: Int)
    private data class Target(val group: Tracks.Group, val index: Int, val ordinal: Int) {
        private val format: Format get() = group.getTrackFormat(index)
        val selected: Boolean get() = group.isTrackSelected(index)
        val supported: Boolean get() = group.isTrackSupported(index)
        fun reference() = Reference(normalizeLabel(format.label), normalizeLanguage(format.language),
            format.channelCount.takeIf { it > 0 }, ordinal)

        fun semanticScore(ref: Reference): Int {
            val current = reference()
            if (ref.language.isNotEmpty() && current.language.isNotEmpty() && ref.language != current.language) return 0
            if (ref.channels != null && current.channels != null && ref.channels != current.channels) return 0
            return (if (ref.label.isNotEmpty() && ref.label == current.label) 8 else 0) +
                (if (ref.language.isNotEmpty() && ref.language == current.language) 4 else 0) +
                (if (ref.channels != null && ref.channels == current.channels) 2 else 0)
        }
    }

    private fun Tracks.targets(type: Int): List<Target> = buildList {
        groups.filter { it.type == type }.forEach { group ->
            repeat(group.length) { index -> add(Target(group, index, size)) }
        }
    }

    private companion object {
        val whitespace = Regex("\\s+")
        val languageCodes: Map<String, String> by lazy {
            buildMap {
                Locale.getISOLanguages().forEach { code ->
                    put(code, code)
                    runCatching { Locale.forLanguageTag(code).isO3Language }.getOrNull()?.let { put(it, code) }
                }
                // ISO 639-2 bibliographic aliases differ from Java's terminologic codes.
                putAll(mapOf("chi" to "zh", "ger" to "de", "fre" to "fr", "dut" to "nl",
                    "cze" to "cs", "gre" to "el", "rum" to "ro", "slo" to "sk",
                    "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my",
                    "geo" to "ka", "ice" to "is", "mac" to "mk", "may" to "ms",
                    "per" to "fa", "tib" to "bo", "wel" to "cy"))
            }
        }
        fun normalizeLabel(value: String?): String = Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFKC)
            .trim().lowercase(Locale.ROOT).replace(whitespace, " ")
        fun normalizeLanguage(value: String?): String {
            val parts = value.orEmpty().trim().replace('_', '-').lowercase(Locale.ROOT).split('-')
            val primary = parts.first()
            if (primary.isBlank() || primary == "und") return ""
            return listOf(languageCodes[primary] ?: primary).plus(parts.drop(1)).joinToString("-")
        }
    }
}
