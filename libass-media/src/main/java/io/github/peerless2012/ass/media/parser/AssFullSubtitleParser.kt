package io.github.peerless2012.ass.media.parser

import androidx.media3.common.Format
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler

/** External ASS stays native; emitting no text cues prevents duplicate Media3 subtitles. */
@UnstableApi
class AssFullSubtitleParser(private val handler: AssHandler, private val track: AssTrack) : SubtitleParser {
    override fun parse(data: ByteArray, offset: Int, length: Int,
        outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
        handler.readFullTrack(track, data, offset, length)
    }
    override fun getCueReplacementBehavior() = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE
}
