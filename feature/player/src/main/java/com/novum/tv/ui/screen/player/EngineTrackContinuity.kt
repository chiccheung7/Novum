package com.novum.tv.ui.screen.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.novum.tv.model.PlaybackPlan
import java.lang.ref.WeakReference
import java.text.Normalizer
import java.util.Locale

/** A signed URL can change during a retry. Without two stable IDs require an exact URL match. */
internal class PlaybackSource(plan: PlaybackPlan) {
    private val id = plan.mediaSourceId?.takeIf { it.isNotBlank() }
    private val url = plan.url
    private val account = plan.accountNamespace

    fun matches(other: PlaybackSource): Boolean = account == other.account &&
        if (id != null && other.id != null) id == other.id else url == other.url
}

/**
 * One-shot track handoff for an engine replacement. This is deliberately separate from
 * persisted item preferences: native engines can rename tracks and assign different IDs.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class EngineTrackContinuity {
    private var snapshot: Snapshot? = null
    private var capturedPlayer: WeakReference<Player>? = null
    private var managedPlayer: WeakReference<Player>? = null
    private var managedItem: WeakReference<MediaItem>? = null
    private val appliedTypes = mutableSetOf<Int>()

    fun capture(player: Player) {
        val plan = player.activePlaybackPlan()
        if (plan == null) {
            clear()
            return
        }
        val source = PlaybackSource(plan)
        val tracks = player.currentTracks
        val parameters = player.trackSelectionParameters
        val audio = tracks.targets(C.TRACK_TYPE_AUDIO)
        val text = tracks.targets(C.TRACK_TYPE_TEXT)
        val retained = snapshot?.takeIf { it.source.matches(source) }
        val receivingHandoff = retained != null && capturedPlayer?.get() !== player
        fun awaiting(type: Int): Boolean = receivingHandoff &&
            (managedPlayer?.get() !== player || type !in appliedTypes)
        // An override records a user command before a native snapshot acknowledges it.
        // Capturing selected bits alone in that interval would restore the old default.
        val audioOverride = audio.overrideSelection(parameters, C.TRACK_TYPE_AUDIO)
        val textOverride = text.overrideSelection(parameters, C.TRACK_TYPE_TEXT)
        val audioReference = audioOverride?.reference()
            ?: retained?.audio?.takeIf { awaiting(C.TRACK_TYPE_AUDIO) }
            ?: audio.firstOrNull { it.selected }?.reference()
            ?: retained?.audio?.takeIf { receivingHandoff || audio.isEmpty() }
        val textReference = textOverride?.reference()
            ?: retained?.text?.takeIf { awaiting(C.TRACK_TYPE_TEXT) }
            ?: text.firstOrNull { it.selected }?.reference()
            ?: retained?.text?.takeIf { receivingHandoff || text.isEmpty() }
        val textDisabled = when {
            C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes -> true
            textOverride != null -> false
            awaiting(C.TRACK_TYPE_TEXT) -> retained?.textDisabled == true
            text.any { it.selected } -> false
            receivingHandoff -> checkNotNull(retained).textDisabled
            else -> text.isNotEmpty()
        }
        // An intermediate empty track event must not erase an earlier usable handoff.
        if (audio.isEmpty() && text.isEmpty() && !textDisabled) {
            if (snapshot?.source?.matches(source) != true) clear()
            if (snapshot == null) capturedPlayer = WeakReference(player)
            return
        }
        snapshot = Snapshot(
            source,
            audioReference,
            textReference,
            textDisabled,
        )
        capturedPlayer = WeakReference(player)
        managedPlayer = null
        managedItem = null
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
        val item = player.currentMediaItem ?: return false
        if (managedPlayer?.get() === player) {
            // A line retry replaces the item on the same player, even for an identical URL.
            // Its track groups must resolve the latest manual choices through PlayerScreen.
            if (managedItem?.get() !== item) {
                clear()
                return false
            }
            if (C.TRACK_TYPE_AUDIO in appliedTypes && C.TRACK_TYPE_TEXT in appliedTypes) return true
        } else {
            val plan = player.activePlaybackPlan() ?: return false
            if (!saved.source.matches(PlaybackSource(plan))) {
                clear()
                return false
            }
            managedPlayer = WeakReference(player)
            managedItem = WeakReference(item)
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
            val best = semantic.filter { it.second == bestScore }.map { it.first }
            // IDs can change between engines. Only use a unique ID among equally good
            // candidates, before falling back to their order in the previous player.
            val target = best.singleOrNull()
                ?: ref.formatId?.let { id -> best.singleOrNull { it.formatId == id } }
                ?: best.firstOrNull { it.ordinal == ref.ordinal }
                ?: supported.firstOrNull { best.isEmpty() && it.ordinal == ref.ordinal && it.compatibleLanguage(ref) }
                ?: continue
            appliedTypes += type
            builder = builder.clearOverridesOfType(type)
                .setTrackTypeDisabled(type, false)
                .setOverrideForType(TrackSelectionOverride(target.group.mediaTrackGroup, target.index))
            changed = true
        }
        if (changed) player.trackSelectionParameters = builder.build()
        return true
    }

    /** A late track list must not reinstate a choice superseded by the remote. */
    fun onManualSelection(player: Player, isText: Boolean) {
        if (managedPlayer?.get() === player) {
            appliedTypes += if (isText) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO
        }
    }

    private fun clear() {
        snapshot = null
        capturedPlayer = null
        managedPlayer = null
        managedItem = null
        appliedTypes.clear()
    }

    private data class Snapshot(val source: PlaybackSource, val audio: Reference?, val text: Reference?, val textDisabled: Boolean)
    private data class Reference(val label: String, val language: String, val channels: Int?, val ordinal: Int, val formatId: String?)
    private data class Target(val group: Tracks.Group, val index: Int, val ordinal: Int) {
        private val format: Format get() = group.getTrackFormat(index)
        val formatId: String? get() = format.id?.takeIf { it.isNotBlank() }
        val selected: Boolean get() = group.isTrackSelected(index)
        val supported: Boolean get() = group.isTrackSupported(index)
        fun reference() = Reference(normalizeLabel(format.label), normalizeLanguage(format.language),
            format.channelCount.takeIf { it > 0 }, ordinal, formatId)

        fun semanticScore(ref: Reference): Int {
            val current = reference()
            if (!compatibleLanguage(ref)) return 0
            return (if (ref.label.isNotEmpty() && ref.label == current.label) 8 else 0) +
                (if (ref.language.isNotEmpty() && ref.language == current.language) 6
                    else if (ref.language.isNotEmpty() && current.language.isNotEmpty()) 4 else 0) +
                (if (ref.channels != null && ref.channels == current.channels) 2 else 0)
        }

        fun compatibleLanguage(ref: Reference): Boolean {
            val language = reference().language
            if (ref.language.isEmpty() || language.isEmpty()) return true
            if (ref.language.substringBefore('-') != language.substringBefore('-')) return false
            val previousScript = script(ref.language)
            val currentScript = script(language)
            return previousScript == null || currentScript == null || previousScript == currentScript
        }
    }

    private fun Tracks.targets(type: Int): List<Target> = buildList {
        groups.filter { it.type == type }.forEach { group ->
            repeat(group.length) { index -> add(Target(group, index, size)) }
        }
    }

    private fun List<Target>.overrideSelection(parameters: TrackSelectionParameters, type: Int): Target? {
        val override = parameters.overrides.values.firstOrNull { it.mediaTrackGroup.type == type } ?: return null
        return override.trackIndices.firstNotNullOfOrNull { index ->
            firstOrNull { it.group.mediaTrackGroup == override.mediaTrackGroup && it.index == index && it.supported }
        }
    }

    internal companion object {
        private val whitespace = Regex("\\s+")
        private val languageCodes: Map<String, String> by lazy {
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
        private fun script(language: String): String? = language.split('-').firstOrNull { it.length == 4 }
    }
}

/** Apply defaults once without erasing an engine handoff that completed before this effect ran. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class EngineLanguagePreferences {
    private var audio: String? = null
    private var text: String? = null

    fun apply(player: Player, audio: String, text: String) {
        val current = player.trackSelectionParameters
        // 旧版以简繁区分音轨。等价的语言码变化不应清除用户已经手选的音轨。
        val audioTag = when (val tag = EngineTrackContinuity.normalizeLanguage(audio)) {
            "zht" -> "zh"
            else -> tag
        }
        var builder = current.buildUpon()
            .setPreferredAudioLanguage(audioTag.ifBlank { null })
            .setPreferredTextLanguage(subtitleLanguageTag(text))
        if (this.audio != null && this.audio != audioTag) builder = builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        if (this.text != null && this.text != text) builder = builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        this.audio = audioTag
        this.text = text
        val next = builder.build()
        if (next != current) player.trackSelectionParameters = next
    }
}
