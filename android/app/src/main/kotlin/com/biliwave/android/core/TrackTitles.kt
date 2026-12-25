package com.biliwave.android.core

private val SONG_BRACKET_REGEX = Regex("《([^》]{1,48})》")
private val REMOVE_TAGS_REGEX = Regex(
    "(?i)【[^】]*】|\\[[^\\]]*\\]|（[^）]*(?:无损|Hi-?Res|音质|歌词|现场|Live|MV|翻唱)[^）]*）",
)
private val TRIM_SEPARATORS_REGEX = Regex("^[\\s\\-–—|｜·]+|[\\s\\-–—|｜·]+$")

private val PART_TAGS = Regex(
    """(?i)(?:[\s·_+/-]*(?:SDR|HDR(?:10)?|[248]K|\d{3,4}P|P\s*\d++|\d++|纯享版|完整版|伴奏|Live|MV))+""",
)
private val NUMERIC_PART_REGEX = Regex("""^\d+$""")
private val P_INDEX_PART_REGEX = Regex("""(?i)^P\s*\d+$""")
private val CN_EPISODE_PART_REGEX = Regex("""^第?\s*\d+\s*[集话期]$""")

internal fun cleanSongTitle(raw: String): String {
    val title = raw.trim()
    val song = SONG_BRACKET_REGEX.find(title)?.groupValues?.get(1)?.trim()
    if (!song.isNullOrEmpty()) return song
    val withoutTags = REMOVE_TAGS_REGEX.replace(title, "")
    return TRIM_SEPARATORS_REGEX.replace(withoutTags, "").trim().ifEmpty { title }
}

internal fun TrackItem.hasGenericPartTitle(): Boolean {
    if (collectionTitle.isNullOrBlank()) return false
    val part = title.trim()
    if (part.isEmpty()) return true
    // BW-090: never misclassify 2-4 char song titles (e.g. 晴天 / 夜曲 / Хоп) as generic part labels;
    // only fall back to collectionTitle on explicit index/episode/quality/edition patterns.
    return NUMERIC_PART_REGEX.matches(part) ||
        P_INDEX_PART_REGEX.matches(part) ||
        CN_EPISODE_PART_REGEX.matches(part) ||
        PART_TAGS.matches(part)
}

internal val TrackItem.playbackPartSuffix: String
    get() {
        val part = title.trim()
        if (!hasGenericPartTitle() || part.isEmpty() || part == collectionTitle?.trim()) return ""
        return " · $part"
    }

internal val TrackItem.playbackTitle: String
    get() = if (hasGenericPartTitle()) collectionTitle.orEmpty().trim() + playbackPartSuffix else title

internal val TrackItem.lyricsTitle: String
    get() = if (hasGenericPartTitle()) cleanSongTitle(collectionTitle.orEmpty()) else title

// Earlier imports stored the collection name only in album. Restrict that fallback
// to actual multi-part groups so a single song never inherits its album title.
internal fun List<TrackItem>.withMultiPartTitles(): List<TrackItem> {
    val counts = asSequence()
        .filter { it.source == "bilibili" && it.bvid.isNotBlank() && it.isChapter != true }
        .groupingBy { it.bvid }
        .eachCount()
    return map { track ->
        if (track.source == "bilibili" && track.isChapter != true &&
            track.collectionTitle.isNullOrBlank() && track.album.isNotBlank() &&
            (counts[track.bvid] ?: 0) > 1
        ) {
            track.copy(collectionTitle = track.album)
        } else track
    }
}
