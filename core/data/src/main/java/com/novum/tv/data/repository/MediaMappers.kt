package com.novum.tv.data.repository

import com.novum.tv.core.network.ServerAddress
import com.novum.tv.data.remote.emby.EmbyImages
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.remote.emby.PersonDto
import com.novum.tv.data.text.MediaStrings
import com.novum.tv.model.CastMember
import com.novum.tv.model.Episode
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.MediaTrackOption
import com.novum.tv.model.MediaVersionOption
import com.novum.tv.model.MediaDetail
import com.novum.tv.model.MediaItem
import com.novum.tv.model.MediaLibrary
import com.novum.tv.model.Season
import com.novum.tv.model.WatchState
import java.util.Locale

/**
 * DTO → 领域模型映射层。
 *
 * 只做「Emby DTO → 领域模型」的纯转换：Emby View/条目/季/集/人物/版本 →
 * 领域库/条目/季/集/演职员/版本，以及首页聚合条目（toHomeEntry）。
 */

/** 有些网关只更新百分比。缺少观看数据时保留该条目作为未看候选。 */
internal fun ItemDto.isPlaybackComplete(): Boolean = UserData?.let { it.Played || it.PlayedPercentage >= 100.0 } == true

internal fun ItemDto.toWatchState(): WatchState {
    val played = isPlaybackComplete()
    return WatchState(
        isFavorite = UserData?.IsFavorite,
        played = played,
        resumePositionMs = if (played) 0L else (UserData?.PlaybackPositionTicks ?: 0L) / TICKS_PER_MS,
        childCount = ChildCount ?: RecursiveItemCount,
        unplayedCount = UserData?.UnplayedItemCount,
    )
}

/** Emby View → 领域媒体库。 */
internal fun ItemDto.toLibrary(server: String): MediaLibrary? {
    val id = Id ?: return null
    return MediaLibrary(
        id = id,
        name = Name.orEmpty(),
        kind = CollectionType,
        itemCount = ChildCount,
        imageUrl = ImageTags["Primary"]?.let { tag ->
            EmbyImages.primary(server = server, itemId = id, tag = tag)
        },
    )
}

/**
 * Emby 条目 → 领域条目。
 *
 * @param server 服务器地址，用于拼接海报。
 */
internal fun ItemDto.toMediaItem(server: String, strings: MediaStrings): MediaItem? {
    val id = Id ?: return null
    val primaryTag = ImageTags["Primary"]
    // 网格卡使用 Primary 竖版海报。
    return MediaItem(
        id = id,
        title = Name.orEmpty(),
        type = Type,
        year = ProductionYear,
        rating = CommunityRating,
        imageUrl = primaryTag?.let {
            EmbyImages.primary(server = server, itemId = id, tag = it)
        },
        subtitle = buildSubtitle(strings),
    )
}

/** 拼副标题：年份与类型标签；类型文案由 [MediaStrings] 提供。 */
private fun ItemDto.buildSubtitle(strings: MediaStrings): String? {
    val typeLabel = when (Type) {
        "Movie" -> strings.typeMovie()
        "Series" -> strings.typeSeries()
        "Episode" -> SeriesName ?: strings.typeEpisode()
        "BoxSet" -> strings.typeBoxSet()
        else -> null
    }
    val parts = listOfNotNull(ProductionYear?.toString(), typeLabel)
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/**
 * Hero/详情信息块共用格式标志：分辨率档 +
 * 视频动态范围 + 视频编码 + 音频 Profile + 音频编码。
 *
 * VideoRangeType 精细枚举（Emby 10.9+）：DOVI*（杜比视界）/ HDR10+ / HDR10 / HLG；
 * 老服务器回退 VideoRange（HDR / DOVI / HLG）；SDR 产标签，HLG 用自己的名字
 * （实底胶囊同排）。
 * **无视频流（剧集条目，流挂在分集上）不产任何标签**——else 判 SDR 只对
 * 「有视频流但普通画质」成立，避免为没有视频流的剧集条目生成 SDR 徽章。
 */
private class FormatBadges(
    val videoFormats: List<String>,
    val videoCodec: String?,
    val resolution: String?,
    val audioProfile: String?,
    val audioFormat: String?,
)

/** 从 MediaStreams 解析 [FormatBadges]；[toHomeEntry] 与 [toDetail] 共用。 */
private fun ItemDto.formatBadges(): FormatBadges {
    val videoStream = MediaStreams.firstOrNull { it.Type == "Video" }
    val videoFormatLabel = videoStream?.videoRangeLabel()
    val audioStream = MediaStreams.firstOrNull { it.Type == "Audio" }
    return FormatBadges(
        videoFormats = listOfNotNull(videoFormatLabel),
        videoCodec = videoStream?.Codec?.uppercase()?.takeIf { it.isNotBlank() },
        resolution = videoStream?.let {
            when {
                (it.Height ?: 0) >= 2160 -> "4K"
                (it.Height ?: 0) >= 720 -> "HD"
                else -> null
            }
        },
        audioProfile = audioStream
            ?.Profile?.takeIf { it.contains("Atmos", ignoreCase = true) }?.let { "Dolby Atmos" },
        audioFormat = audioStream
            ?.Codec?.uppercase()?.takeIf { it.isNotBlank() },
    )
}

/**
 * 视频流 → 动态范围展示名（[FormatBadges] 与版本选项两处共用；SDR/HLG 也产标签）。
 *
 * VideoRangeType 精细枚举（Emby 10.9+）：DOVI*（杜比视界）/ HDR10+ / HDR10 / HLG；
 * 老服务器回退 VideoRange（HDR / DOVI / HLG）。**else 判 SDR 只对「有流但普通
 * 画质」成立**——调用方必须先确认有视频流再调用（无流返回 null）。
 */
private fun MediaStreamDto.videoRangeLabel(): String? = when {
    VideoRangeType?.startsWith("DOVI") == true ||
        VideoRange?.contains("Dolby", ignoreCase = true) == true ||
        VideoRange == "DOVI" -> "Dolby Vision"
    VideoRangeType == "HDR10+" -> "HDR10+"
    // HLG 是 HDR 的一种（BBC/NHK 广播口径）；老服务器只在 VideoRange 里给 "HLG"
    VideoRangeType == "HLG" || VideoRange == "HLG" -> "HLG"
    VideoRangeType == "HDR10" ||
        VideoRange?.contains("HDR10", ignoreCase = true) == true ||
        VideoRange == "HDR" -> "HDR10"
    else -> "SDR"
}

/**
 * 单个 MediaSource → 版本选项（详情条目与分集两处共用）。
 *
 * 版本选项展示清晰度、动态范围和码率；名称及 SxxExx 前缀由界面拼接。
 * 服务端未提供视频流规格时回退到 [MediaVersionOption.label]。
 *
 * @param index 列表下标，版本名缺失时的兜底序号。
 * @param server 服务端地址，用于校验外挂字幕的播放地址。
 */
private fun MediaSourceDto.toVersionOption(index: Int, server: String, strings: MediaStrings): MediaVersionOption? {
    val sourceId = Id ?: return null
    val video = MediaStreams.firstOrNull { it.Type == "Video" }
    val height = video?.Height ?: 0
    val resolution = when {
        height >= 2160 -> "4K"
        height >= 1300 -> "1440p"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> null
    }
    return MediaVersionOption(
        sourceId = sourceId,
        label = Name?.takeIf { it.isNotBlank() } ?: strings.versionLabel(index + 1),
        resolution = resolution,
        dynamicRange = video?.videoRangeLabel(),
        bitrate = video?.BitRate?.takeIf { it > 0 }?.let(::formatBitrate),
        width = video?.Width?.takeIf { it > 0 },
        height = video?.Height?.takeIf { it > 0 },
        codec = video?.Codec?.takeIf { it.isNotBlank() },
        container = Container?.takeIf { it.isNotBlank() },
        frameRate = listOfNotNull(video?.FrameRate, video?.AverageFrameRate, video?.RealFrameRate)
            .firstOrNull { it.isFinite() && it > 0f },
        sizeBytes = Size?.takeIf { it > 0 },
        durationMs = RunTimeTicks?.takeIf { it > 0 }?.div(10_000L),
        bitDepth = video?.BitDepth?.takeIf { it > 0 },
        audioDetails = MediaStreams.filter { it.Type == "Audio" }.mapNotNull { it.versionTrackDetail() },
        subtitleDetails = MediaStreams.filter { it.Type == "Subtitle" }.mapNotNull { it.versionTrackDetail() },
        audioTracks = MediaStreams.detailTracks("Audio", server, strings),
        subtitleTracks = MediaStreams.detailTracks("Subtitle", server, strings),
        selection = versionSelection(video),
    )
}

private fun List<MediaStreamDto>.detailTracks(type: String, server: String, strings: MediaStrings): List<MediaTrackOption> =
    filter { it.Type == type }.mapIndexedNotNull { index, stream ->
        val audio = type == "Audio"
        // DeliveryUrl can identify a sidecar even without IsExternal. Apply the same MIME
        // filter as externalSubtitles, leaving embedded formats to the container extractor.
        val external = !audio && (stream.IsExternal || stream.DeliveryUrl?.takeIf { it.isNotBlank() }
            ?.let { ServerAddress.resolveUrl(server, it) } != null)
        if (external && stream.Codec.toSubtitleMime() == null) return@mapIndexedNotNull null
        MediaTrackOption(
            label = stream.versionTrackDetail()
                ?: if (audio) strings.audioTrackLabel(index + 1) else strings.subtitleTrackLabel(index + 1),
            language = stream.Language?.takeIf { it.isNotBlank() },
            default = stream.IsDefault,
            rawLabel = (if (external) stream.DisplayTitle ?: stream.Title else stream.Title).orEmpty(),
            channels = stream.Channels?.takeIf { audio && it > 0 },
        )
    }

private fun MediaStreamDto.versionTrackDetail(): String? =
    DisplayTitle?.takeIf { it.isNotBlank() } ?: Title?.takeIf { it.isNotBlank() }
    ?: listOfNotNull(Language?.takeIf { it.isNotBlank() }, Codec?.takeIf { it.isNotBlank() },
        Channels?.takeIf { it > 0 }?.toString()).joinToString(" · ").takeIf { it.isNotBlank() }

/** 视频码率 → 展示串（1 Mbps 以上给一位小数，否则 kbps）。 */
private fun formatBitrate(bps: Long): String = when {
    bps >= 1_000_000 -> String.format(java.util.Locale.US, "%.1f Mbps", bps / 1_000_000.0)
    bps >= 1_000 -> "${bps / 1_000} kbps"
    else -> "$bps bps"
}

    /** People[] → 演职员模型。 */
    internal fun ItemDto.toCastMembers(server: String, strings: MediaStrings): List<CastMember> =
        People.toCastMembers(server, strings)

    /** People[] → 演职员模型（详情/季级聚合共用）。 */
    internal fun List<PersonDto>.toCastMembers(server: String, strings: MediaStrings): List<CastMember> {
        // 保留服务器人物顺序；同人兼任多个职位时优先展示演员记录及其角色、头像。
        // 不能简单保留第一条，否则 Director 排在 Actor 前会把演员显示成导演。
        val people = LinkedHashMap<String, PersonDto>()
        forEach { person ->
            val key = person.castKey() ?: return@forEach
            people[key] = people[key]?.preferredCastRecord(person) ?: person
        }
        return people.values.mapNotNull { it.toCastMember(server, strings) }
    }

    private fun PersonDto.castKey(): String? =
        Name?.trim()?.takeIf { it.isNotBlank() }?.let { name ->
            Id?.takeIf { it.isNotBlank() } ?: name.lowercase(Locale.ROOT)
        }

    private fun PersonDto.preferredCastRecord(other: PersonDto): PersonDto {
        fun PersonDto.priority(): Int = when {
            Type.equals("Actor", ignoreCase = true) -> 0
            Type.equals("GuestStar", ignoreCase = true) -> 1
            else -> 2
        }
        val preferred = if (other.priority() < priority()) other else this
        val fallback = if (preferred === this) other else this
        // 不把不同姓名或不同人物的头像拼到一起；只在同一身份内补缺失的头像版本。
        return if (Name?.trim().equals(other.Name?.trim(), ignoreCase = true)) {
            preferred.copy(
                PrimaryImageTag = preferred.imageTag() ?: fallback.imageTag(),
            )
        } else preferred
    }

    /**
     * 多集 `People[]` 合并为季级演职员。
     *
     * 同一演员通常出现在整季各集，客串只出现在个别集：按**出现集数降序**排序，
     * 同频次保持首次出现顺序（主角在前）。按人物 id 去重，缺 id 时按姓名。
     */
    internal fun List<ItemDto>.toSeasonCast(server: String, strings: MediaStrings): List<CastMember> {
        val seen = LinkedHashMap<String, Pair<PersonDto, Int>>()
        forEach { dto ->
            val episodePeople = LinkedHashMap<String, PersonDto>()
            for (person in dto.People) {
                val key = person.castKey() ?: continue
                episodePeople[key] = episodePeople[key]?.preferredCastRecord(person) ?: person
            }
            for ((key, person) in episodePeople) {
                val existing = seen[key]
                seen[key] = if (existing == null) {
                    person to 1
                } else {
                    existing.first.preferredCastRecord(person) to (existing.second + 1)
                }
            }
        }
        return seen.values
            .sortedByDescending { (_, count) -> count }
            .mapNotNull { (person, _) -> person.toCastMember(server, strings) }
            .take(MAX_CAST)
    }

    /** 单个人物 → 演职员模型；姓名缺失（无法上屏）返回 null。 */
    private fun PersonDto.toCastMember(server: String, strings: MediaStrings): CastMember? {
        val name = Name?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return CastMember(
            name = name,
            role = Role?.takeIf { it.isNotBlank() } ?: Type.personTypeLabel(strings),
            imageUrl = Id?.takeIf { it.isNotBlank() }?.let { personId ->
                imageTag()?.let { tag ->
                    EmbyImages.primary(
                        server = server,
                        itemId = personId,
                        tag = tag,
                        maxWidth = 240,
                    )
                }
            },
            id = Id?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * 头像版本号：`/Items` 的 `People[]` 用平铺的 `PrimaryImageTag`，
     * `/Persons` 端点则放在 `ImageTags.Primary`。两个口径都要认。
     */
    internal fun PersonDto.imageTag(): String? =
        PrimaryImageTag?.takeIf { it.isNotBlank() }
            ?: ImageTags[IMAGE_TAG_PRIMARY]?.takeIf { it.isNotBlank() }

    /**
     * 服务器人物结果 → UI 使用的人物引用。
     *
     * 缺 id（无法导航到人物页）或缺姓名（无法展示/匹配）时返回 null。
     *
     * @param server 服务器地址，用于拼接头像。
     */
    internal fun PersonDto.toPersonRef(server: String): PersonRef? {
        val personId = Id?.takeIf { it.isNotBlank() } ?: return null
        val name = Name?.takeIf { it.isNotBlank() } ?: return null
        return PersonRef(
            name = name,
            personId = personId,
            imageUrl = EmbyImages.primary(
                server = server,
                itemId = personId,
                tag = imageTag(),
                maxWidth = 240,
            ),
        )
    }

    /**
     * Emby 条目 → 详情模型。
     *
     * @param server 服务器地址，用于拼接图片。
     * @param fallbackId 服务端未返回 id 时的兜底值（即请求的 itemId）。
     */
    internal fun ItemDto.toDetail(server: String, fallbackId: String, strings: MediaStrings): MediaDetail {
    val itemId = Id ?: fallbackId
    val watch = toWatchState()
    // 格式标志与首页 Hero 共用同一映射。
    val detailBadges = formatBadges()
    return MediaDetail(
        id = itemId,
        title = Name.orEmpty(),
        type = Type,
        year = ProductionYear,
        rating = CommunityRating,
        officialRating = OfficialRating,
        runtimeMinutes = RunTimeTicks?.let { (it / TICKS_PER_MINUTE).toInt() },
        overview = Overview?.takeIf { it.isNotBlank() },
        genres = Genres,
        posterUrl = ImageTags["Primary"]?.let {
            EmbyImages.primary(server = server, itemId = itemId, tag = it)
        },
        backdropUrl = BackdropImageTags.firstOrNull()?.let {
            EmbyImages.backdrop(server = server, itemId = itemId, tag = it)
        },
        logoUrl = clearLogoUrl(server, itemId),
        videoFormats = detailBadges.videoFormats,
        videoCodec = detailBadges.videoCodec,
        resolution = detailBadges.resolution,
        audioProfile = detailBadges.audioProfile,
        audioFormat = detailBadges.audioFormat,
        isFavorite = watch.isFavorite,
        played = watch.played,
        resumePositionMs = watch.resumePositionMs,
        childCount = watch.childCount,
        unplayedCount = watch.unplayedCount,
        premiereDate = PremiereDate?.take(10),
        status = Status,
        cast = toCastMembers(server, strings).take(MAX_CAST),
        // 多个 MediaSource 提供版本选项，单版本不显示选择浮层。
        versions = MediaSources.mapIndexedNotNull { index, sourceDto ->
            sourceDto.toVersionOption(index, server, strings)
        }.distinctBy { it.sourceId },
        studios = Studios.mapNotNull { it.Name },
        // 展示可选择的字幕和音轨，优先使用 DisplayTitle；默认轨标记供偏好界面高亮。
        audioTracks = MediaStreams.detailTracks("Audio", server, strings).take(16),
        subtitleTracks = MediaStreams.detailTracks("Subtitle", server, strings).take(16),
        // 分集定位三件套：播放器的上一集/下一集按它们找同季邻居
        seriesId = SeriesId, seriesTitle = SeriesName,
        seasonIndex = ParentIndexNumber,
        index = IndexNumber,
    )
}

/** Emby 人物类型的中文标签（经 [MediaStrings]）；未知类型返回 null，界面上就不显示职位。 */
private fun String?.personTypeLabel(strings: MediaStrings): String? = when (this) {
    "Actor" -> strings.roleActor()
    "Director" -> strings.roleDirector()
    "Writer" -> strings.roleWriter()
    "Producer" -> strings.roleProducer()
    "Composer" -> strings.roleComposer()
    "GuestStar" -> strings.roleGuestStar()
    else -> null
}

/** Emby 季 → 领域季。 */
internal fun ItemDto.toSeason(index: Int, strings: MediaStrings): Season? {
    val id = Id ?: return null
    val number = IndexNumber ?: (index + 1)
    return Season(
        id = id,
        name = Name?.takeIf { it.isNotBlank() } ?: strings.seasonLabel(number),
        index = number,
        episodeCount = ChildCount ?: RecursiveItemCount,
        // 未看集数来自季的 UserData（服务端支持才有）；季下拉默认季与元信息用它
        unplayedCount = UserData?.UnplayedItemCount,
    )
}

/**
 * Emby 分集 → 领域分集。
 *
 * @param server 服务器地址。
 * @param index 列表下标，服务端未给集号时作为兜底。
 */
internal fun ItemDto.toEpisode(server: String, index: Int, strings: MediaStrings): Episode? {
    val id = Id ?: return null
    val userData = UserData
    val played = isPlaybackComplete()
    // 优先使用所属剧集的横版主视觉，依次回退到背景图、海报；缺失时使用分集图。
    val seriesWideUrl = SeriesId?.let { sid ->
        SeriesThumbImageTag?.let { tag ->
            EmbyImages.thumb(server = server, itemId = sid, tag = tag)
        } ?: EmbyImages.backdrop(server = server, itemId = sid, tag = null)
    }
    return Episode(
        id = id,
        title = Name?.takeIf { it.isNotBlank() } ?: strings.episodeLabel(index + 1),
        seasonIndex = ParentIndexNumber ?: 1,
        index = IndexNumber ?: (index + 1),
        played = played,
        // PlayedItems 接口可能保留旧的 PlaybackPositionTicks，已看状态优先，避免重进页面又出现进度条。
        progressMs = if (played) 0L else userData?.PlaybackPositionTicks?.let { it / TICKS_PER_MS } ?: 0L,
        runtimeMinutes = RunTimeTicks?.let { (it / TICKS_PER_MINUTE).toInt() },
        imageUrl = ImageTags["Primary"]?.let {
            EmbyImages.primary(server = server, itemId = id, tag = it)
        },
        seriesWideUrl = seriesWideUrl,
        overview = Overview?.takeIf { it.isNotBlank() },
        // 集音轨格式：音频编码与 Profile 从首个片源的 MediaStreams 取。
        // 分集没有顶层 MediaStreams（EPISODE_FIELDS 只请求 MediaSources），故走片源口径。
        audioFormat = MediaSources.firstOrNull()?.MediaStreams
            ?.firstOrNull { it.Type == "Audio" }?.Codec
            ?.uppercase()?.takeIf { it.isNotBlank() },
        audioProfile = MediaSources.firstOrNull()?.MediaStreams
            ?.firstOrNull { it.Type == "Audio" }?.Profile
            ?.takeIf { it.contains("Atmos", ignoreCase = true) }?.let { "Dolby Atmos" },
        premiereDate = PremiereDate?.take(10)?.takeIf { it.isNotBlank() },
        // 单集多版本由详情页播放按钮的长按操作选择。
        versions = MediaSources.mapIndexedNotNull { index, sourceDto ->
            sourceDto.toVersionOption(index, server, strings)
        }.distinctBy { it.sourceId },
        seasonId = SeasonId,
    )
}

/** 1 tick = 100ns，即 10,000 ticks = 1ms。 */
private const val TICKS_PER_MS = 10_000L

/** 1 分钟 = 600,000,000 ticks。 */
private const val TICKS_PER_MINUTE = 600_000_000L

/** 详情页最多展示的演职员数量，避免超长列表拖慢首帧。 */
private const val MAX_CAST = 20

/**
 * Emby 条目 → 首页聚合条目。
 *
 * @param server 服务器地址，用于拼接图片。
 */
internal fun ItemDto.toHomeEntry(
    server: String,
    strings: MediaStrings,
    resumeLogoTags: Map<String, String>? = null,
): HomeEntry? {
    val id = Id ?: return null
    val userData = UserData
    val runtimeTicks = RunTimeTicks
    val positionTicks = userData?.PlaybackPositionTicks
    val played = isPlaybackComplete()
    val progress = if (!played && runtimeTicks != null && runtimeTicks > 0L &&
        positionTicks != null && positionTicks > 0L
    ) {
        (positionTicks.toFloat() / runtimeTicks).coerceIn(0f, 1f)
    } else {
        null
    }
    // 剩余分钟（继续观看卡文案）：有进度且时长已知才算
    val remainingMinutes = if (progress != null && runtimeTicks != null && positionTicks != null) {
        ((runtimeTicks - positionTicks).coerceAtLeast(0L) / TICKS_PER_MINUTE).toInt().takeIf { it > 0 }
    } else {
        null
    }
    // Hero 信息块格式标志与详情页共用 formatBadges()。
    val badges = formatBadges()
    val primaryTag = ImageTags["Primary"]
    // 16:9 卡片行优先使用横版缩略图，避免竖版海报裁切主体。
    val ownThumbTag = ImageTags["Thumb"]
    // 2:3 海报行（分库行/搜索/收藏）用 Primary 竖版海报
    val posterUrl = primaryTag?.let { tag ->
        EmbyImages.primary(server = server, itemId = id, tag = tag)
    }
    // 跨模块的属性无法智能转换，先落到局部变量
    val parentThumbId = ParentThumbItemId
    val parentThumbTag = ParentThumbImageTag
    // 图片回退顺序：Thumb → Backdrop → Primary → 父级图。
    val backdropTag = BackdropImageTags.firstOrNull()
    // 分集往往没有自己的海报，回落到所属剧集的横版缩略图
    val imageUrl = when {
        ownThumbTag != null -> EmbyImages.thumb(server = server, itemId = id, tag = ownThumbTag)
        backdropTag != null -> EmbyImages.backdrop(server = server, itemId = id, tag = backdropTag)
        primaryTag != null -> posterUrl
        parentThumbId != null && parentThumbTag != null -> EmbyImages.primary(
            server = server,
            itemId = parentThumbId,
            tag = parentThumbTag,
        )

        else -> null
    }
    // 继续观看行优先使用所属剧集的横版主视觉，缺失时回落到分集图片解析结果。
    val seriesWideUrl = SeriesId?.let { sid ->
        SeriesThumbImageTag?.let { tag ->
            EmbyImages.thumb(server = server, itemId = sid, tag = tag)
        } ?: EmbyImages.backdrop(server = server, itemId = sid, tag = null)
    }
    val isEpisode = Type == "Episode"
    return HomeEntry(
        id = id,
        title = when (Type) {
            "Episode" -> SeriesName?.takeIf { it.isNotBlank() } ?: Name.orEmpty()
            else -> Name.orEmpty()
        },
        subtitle = when (Type) {
            // 继续观看行第二行显示 `SxxExx · 分集标题`；标题仅为集号时不重复显示。
            "Episode" -> buildString {
                val epLabel = if (ParentIndexNumber != null && IndexNumber != null) {
                    "S%02dE%02d".format(ParentIndexNumber, IndexNumber)
                } else {
                    ""
                }
                if (epLabel.isNotEmpty()) append(epLabel)
                val rawName = Name?.takeIf { it.isNotBlank() }
                // 标题与序号重复（如 Name = "第3集" / "S01E03"）时不重复显示
                val isDuplicate = rawName != null && (
                    rawName.replace(" ", "").equals(epLabel, ignoreCase = true) ||
                        rawName.matches(Regex("^[Ss][0-9]+[Ee][0-9]+$")) ||
                        (IndexNumber != null && rawName.matches(Regex("^第[ ]*${IndexNumber}[ ]*集$")))
                    )
                if (rawName != null && !isDuplicate) {
                    if (epLabel.isNotEmpty()) append(" · ")
                    append(rawName)
                }
            }.takeIf { it.isNotBlank() } ?: buildSubtitle(strings)

            // 电影第二行显示发行年份和片长；片长缺失时回退到类型标签。
            "Movie" -> buildList {
                ProductionYear?.let { add(it.toString()) }
                RunTimeTicks?.takeIf { it > 0 }?.let {
                    add(strings.runtimeLabel((it / TICKS_PER_MINUTE).toInt()))
                }
            }.takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: buildSubtitle(strings)

            else -> buildSubtitle(strings)
        },
        imageUrl = if (isEpisode) seriesWideUrl ?: imageUrl else imageUrl,
        posterUrl = if (isEpisode) seriesWideUrl ?: posterUrl else posterUrl,
        backdropUrl = BackdropImageTags.firstOrNull()?.let {
            EmbyImages.backdrop(server = server, itemId = id, tag = it)
        },
        overview = Overview?.takeIf { it.isNotBlank() },
        rating = CommunityRating,
        year = ProductionYear,
        type = Type,
        seriesId = SeriesId,
        progress = progress,
        remainingMinutes = remainingMinutes,
        isFavorite = userData?.IsFavorite ?: false,
        isPlayed = played,
        officialRating = OfficialRating,
        runtimeMinutes = RunTimeTicks?.takeIf { it > 0 }?.let { (it / TICKS_PER_MINUTE).toInt() },
        genres = Genres.take(3),
        videoFormats = badges.videoFormats,
        videoCodec = badges.videoCodec,
        resolution = badges.resolution,
        audioProfile = badges.audioProfile,
        audioFormat = badges.audioFormat,
        logoUrl = clearLogoUrl(server, id, resumeLogoTags),
    )
}

/** 详情和首页共用 Logo 来源，保留 Emby 指定的祖先 id 与图片缓存版本。 */
private fun ItemDto.clearLogoUrl(server: String, itemId: String, resumeTags: Map<String, String>? = null): String? {
    (ImageTags["Logo"]?.takeIf { it.isNotBlank() } ?: resumeTags?.get(itemId))?.let { tag ->
        return EmbyImages.logo(server = server, itemId = itemId, tag = tag)
    }
    ParentLogoItemId?.takeIf { it.isNotBlank() }?.let { parentId ->
        val tag = ParentLogoImageTag?.takeIf { it.isNotBlank() } ?: resumeTags?.get(parentId)
        return EmbyImages.logo(server = server, itemId = parentId, tag = tag)
    }
    // The image endpoint also works without a version tag. Only probe untagged movies on
    // continue-watching cards, where a missing tag is common and the row is lazy-loaded.
    val series = SeriesId?.takeIf { it.isNotBlank() && (Type == "Episode" || resumeTags != null) }
    val owner = series ?: itemId.takeIf { resumeTags != null && it.isNotBlank() } ?: return null
    return EmbyImages.logo(server = server, itemId = owner, tag = resumeTags?.get(owner))
}

/** `ImageTags` 里的头像键名。 */
private const val IMAGE_TAG_PRIMARY = "Primary"
