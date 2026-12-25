package com.biliwave.android.core

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.ui.LibrarySortOrder

/**
 * Pure-function grouping engine for the Android Library view.
 *
 * Groups multi-part Bilibili tracks, chapter-split tracks, and explicit `collectionId` tracks
 * into collapsible [LibraryDisplayEntry.Collection] entries while leaving standalone tracks as
 * [LibraryDisplayEntry.SingleTrack].
 *
 * Zero schema migration is required: existing `library.json` v1 tracks are grouped dynamically
 * from `collectionId`, `isChapter`, and `bvid`.
 */
object LibraryCollectionGrouper {

    private const val PREFIX_CUSTOM = "col:"
    private const val PREFIX_CHAPTER = "chapter:"
    private const val PREFIX_MULTI_PART = "bvid:"
    private const val MIN_COMMON_PREFIX_LENGTH = 4

    private val TRAILING_EPISODE_MARKER_REGEX = Regex(
        """[\s\-–—_·/|｜：:（(\[【,，、.。~～]+(?:第\d*|[Pp]\d*|[Ee][Pp]\.?\d*|\d+)$""",
    )
    private val TRAILING_EPISODE_WORD_REGEX = Regex(
        """[\s·:：\-–—_|｜/、,，.。~～]*[第集期章话节Pp]\s*$""",
    )
    private val TRAILING_SEPARATORS_REGEX = Regex(
        """[\s\-–—_·/|｜：:（(\[【,，、.。~～]+$""",
    )
    private val LEADING_PART_NOISE_REGEX = Regex(
        """^(?:\s*[Pp]\s*\d{1,4}\s*[·:：\-–—_|｜.．、]?\s*|\s*第\s*\d{1,4}\s*[集期章话节]\s*[·:：\-–—_|｜.．、]?\s*)+""",
    )
    private val CLEAN_TITLE_TAGS_REGEX = Regex(
        """(?i)【[^】]*】|\[[^\]]*\]""",
    )
    private val EDGE_SEPARATORS_REGEX = Regex(
        """^[\s\-–—_·/|｜：:]+|[\s\-–—_·/|｜：:]+$""",
    )

    /**
     * Computes the candidate collection grouping key for [track], or `null` if it never groups.
     *
     * Priority (aligned with `biliwave-core::collections::collection_group_key`, `BW-021`/`BW-053`):
     * 1. Non-blank `collectionId` -> `"col:<collectionId>"`
     * 2. Chapter split (`isChapter == true`) -> `"chapter:<cacheKey>"` (falling back to `bvid` when `cacheKey` is absent)
     * 3. Bilibili non-chapter track with non-blank `bvid` -> `"bvid:<bvid>"`
     * 4. All other tracks (e.g. local audio without `collectionId`) -> `null`
     */
    fun groupKeyForTrack(track: TrackItem): String? {
        val customId = track.collectionId?.trim()
        if (!customId.isNullOrEmpty()) {
            return "$PREFIX_CUSTOM$customId"
        }
        val bvid = track.bvid.trim()
        if (track.isChapter == true) {
            val chapterKey = track.cacheKey?.trim()?.takeIf { it.isNotEmpty() }
                ?: bvid.takeIf { it.isNotEmpty() }
                ?: return null
            return "$PREFIX_CHAPTER$chapterKey"
        }
        if (track.source == "bilibili" && bvid.isNotEmpty()) {
            return "$PREFIX_MULTI_PART$bvid"
        }
        return null
    }

    /** Resolves the [LibraryCollectionKind] corresponding to a [groupKey] produced by [groupKeyForTrack]. */
    fun kindForGroupKey(groupKey: String): LibraryCollectionKind = when {
        groupKey.startsWith(PREFIX_CUSTOM) -> LibraryCollectionKind.CUSTOM
        groupKey.startsWith(PREFIX_CHAPTER) -> LibraryCollectionKind.CHAPTERS
        else -> LibraryCollectionKind.MULTI_PART
    }

    /**
     * Returns `true` if [allTracks] contains at least one group with `>= 2` tracks.
     * Used to decide whether to show the `合集` tab in the Library filter bar.
     */
    fun hasAnyCollections(allTracks: List<TrackItem>): Boolean {
        val counts = HashMap<String, Int>()
        for (track in allTracks) {
            val key = groupKeyForTrack(track) ?: continue
            val next = (counts[key] ?: 0) + 1
            if (next >= 2) return true
            counts[key] = next
        }
        return false
    }

    /**
     * Finds the full [LibraryCollectionItem] that [track] belongs to within [allTracks],
     * or returns `null` if [track] is standalone (no group key or fewer than 2 tracks share its key).
     */
    fun findCollectionForTrack(
        allTracks: List<TrackItem>,
        track: TrackItem,
        reversedCollectionKeys: Set<String> = emptySet(),
    ): LibraryCollectionItem? {
        val key = groupKeyForTrack(track) ?: return null
        val members = allTracks.filter { groupKeyForTrack(it) == key }
        if (members.size < 2) return null
        val kind = kindForGroupKey(key)
        val forwardTracks = sortCollectionTracks(members, kind, reversed = false)
        val displayTracks = if (key in reversedCollectionKeys) forwardTracks.reversed() else forwardTracks
        return buildCollectionItem(
            key = key,
            kind = kind,
            allForwardTracks = forwardTracks,
            displayTracks = displayTracks,
            autoExpandedBySearch = false,
            showingMatchedOnly = false,
        )
    }

    /**
     * Sorts tracks belonging to a single collection according to its [kind]:
     * - [LibraryCollectionKind.CHAPTERS]: `(trimStart ASC, page ASC, addedAt ASC)`
     * - [LibraryCollectionKind.MULTI_PART] / [LibraryCollectionKind.CUSTOM]: `(page ASC, addedAt ASC)`
     *
     * When [reversed] is `true`, returns the reversed sequence without mutating the input list.
     */
    fun sortCollectionTracks(
        tracks: List<TrackItem>,
        kind: LibraryCollectionKind,
        reversed: Boolean = false,
    ): List<TrackItem> {
        val forward = when (kind) {
            LibraryCollectionKind.CHAPTERS -> tracks.sortedWith(
                compareBy<TrackItem>({ it.trimStart }, { it.page }, { it.addedAt }, { it.id }),
            )
            LibraryCollectionKind.MULTI_PART,
            LibraryCollectionKind.CUSTOM,
            -> tracks.sortedWith(
                compareBy<TrackItem>({ it.page }, { it.addedAt }, { it.trimStart }, { it.id }),
            )
        }
        return if (reversed) forward.reversed() else forward
    }

    /**
     * Derives the human-readable title for a collection from its forward-ordered [tracks].
     *
     * Priority:
     * 1. First non-blank `collectionTitle`
     * 2. First non-blank `album`
     * 3. Longest common prefix of titles (for `>= 2` tracks, after trimming trailing separators
     *    such as `- _ · / | ： : （ (` and split episode markers, requiring length `>= 4`)
     * 4. Cleaned title of the first forward-ordered track
     * 5. [fallbackBvid] (or `"未命名合集"` if blank)
     */
    fun deriveCollectionTitle(tracks: List<TrackItem>, fallbackBvid: String): String {
        val explicitTitle = tracks.firstNotNullOfOrNull { it.collectionTitle?.trim()?.takeIf(String::isNotEmpty) }
        if (explicitTitle != null) return explicitTitle

        val albumTitle = tracks.firstNotNullOfOrNull { it.album.trim().takeIf(String::isNotEmpty) }
        if (albumTitle != null) return albumTitle

        val nonBlankTitles = tracks.map { it.title.trim() }.filter { it.isNotEmpty() }
        if (nonBlankTitles.size >= 2) {
            val lcp = deriveLongestCommonPrefixTitle(nonBlankTitles)
            if (lcp != null) return lcp
        }

        val firstTitle = nonBlankTitles.firstOrNull()
        if (firstTitle != null) {
            val cleaned = cleanSingleTrackTitle(firstTitle)
            if (cleaned.isNotEmpty()) return cleaned
        }

        return fallbackBvid.trim().ifEmpty { "未命名合集" }
    }

    /**
     * Recommended entry point for Library UI/ViewModel: applies tab filtering ([filterTab])
     * separately from [searchQuery] so collection-level search hits ("match collection title /
     * artist / bvid -> keep all upstream-eligible parts") and part-level search hits ("match only
     * specific part titles -> keep matched parts + `autoExpandedBySearch = true` +
     * `showingMatchedOnly = true`") are distinguished without ambiguity.
     */
    fun buildEntries(
        allTracks: List<TrackItem>,
        sortOrder: LibrarySortOrder,
        filterTab: LibraryFilterTab = LibraryFilterTab.ALL,
        cachedTrackKeys: Set<String> = emptySet(),
        searchQuery: String = "",
        reversedCollectionKeys: Set<String> = emptySet(),
        isTrackCached: (TrackItem) -> Boolean = { track -> isTrackCached(track, cachedTrackKeys) },
    ): List<LibraryDisplayEntry> {
        val upstreamFiltered = when (filterTab) {
            LibraryFilterTab.ALL,
            LibraryFilterTab.COLLECTIONS,
            -> allTracks
            LibraryFilterTab.FAVORITES -> allTracks.filter { it.favorite }
            LibraryFilterTab.CACHED -> allTracks.filter(isTrackCached)
        }
        return buildEntries(
            allTracks = allTracks,
            filteredTracks = upstreamFiltered,
            sortOrder = sortOrder,
            searchQuery = searchQuery,
            collectionsOnly = filterTab == LibraryFilterTab.COLLECTIONS,
            reversedCollectionKeys = reversedCollectionKeys,
        )
    }

    /**
     * Builds grouped and sorted [LibraryDisplayEntry] items from [allTracks] and an upstream
     * [filteredTracks] pool.
     *
     * Important contract for [filteredTracks] when [searchQuery] is non-blank:
     * - Pass the upstream tab-filtered tracks (e.g. favorites/cached filtered, **before** search
     *   filtering) as [filteredTracks] so that a collection-level search hit (title / artist / bvid)
     *   retains all upstream-eligible parts (`showingMatchedOnly = false`), while a part-only hit
     *   retains only matched parts with `autoExpandedBySearch = true` and `showingMatchedOnly = true`.
     * - If a caller still passes a pre-query-filtered subset, part-level hits remain safely marked
     *   with `showingMatchedOnly = true` whenever fewer than `totalCountInLibrary` parts are present.
     */
    fun buildEntries(
        allTracks: List<TrackItem>,
        filteredTracks: List<TrackItem>,
        sortOrder: LibrarySortOrder,
        searchQuery: String = "",
        collectionsOnly: Boolean = false,
        reversedCollectionKeys: Set<String> = emptySet(),
    ): List<LibraryDisplayEntry> {
        if (allTracks.isEmpty() || filteredTracks.isEmpty()) return emptyList()

        // 1. Group allTracks to establish the collection threshold (>= 2 in full library)
        //    and canonical forward-ordered metadata for each collection.
        val allByGroupKey = LinkedHashMap<String, MutableList<TrackItem>>()
        for (track in allTracks) {
            val key = groupKeyForTrack(track) ?: continue
            allByGroupKey.getOrPut(key) { mutableListOf() }.add(track)
        }
        val collectionKeys = allByGroupKey.filterValues { it.size >= 2 }.keys

        // 2. Partition filteredTracks into collection buckets vs standalone tracks.
        val filteredByCollection = LinkedHashMap<String, MutableList<TrackItem>>()
        val standaloneTracks = mutableListOf<TrackItem>()
        for (track in filteredTracks) {
            val key = groupKeyForTrack(track)
            if (key != null && key in collectionKeys) {
                filteredByCollection.getOrPut(key) { mutableListOf() }.add(track)
            } else {
                standaloneTracks.add(track)
            }
        }

        val query = searchQuery.trim()
        val entries = mutableListOf<LibraryDisplayEntry>()

        // 3. Process standalone tracks (omitted when collectionsOnly == true).
        if (!collectionsOnly) {
            for (track in standaloneTracks) {
                if (query.isEmpty() || trackMatchesQuery(track, query)) {
                    entries.add(LibraryDisplayEntry.SingleTrack(track))
                }
            }
        }

        // 4. Process each collection that has at least one upstream-eligible track.
        for ((key, eligibleRaw) in filteredByCollection) {
            if (eligibleRaw.isEmpty()) continue
            val kind = kindForGroupKey(key)
            val allMembers = allByGroupKey[key].orEmpty()
            val allForward = sortCollectionTracks(allMembers, kind, reversed = false)
            val reversed = key in reversedCollectionKeys
            val eligibleOrdered = sortCollectionTracks(eligibleRaw, kind, reversed = reversed)

            val fallbackBvid = allForward.firstNotNullOfOrNull { it.bvid.trim().takeIf(String::isNotEmpty) }.orEmpty()
            val derivedTitle = deriveCollectionTitle(allForward, fallbackBvid)
            val derivedArtist = deriveCollectionArtist(allForward)

            if (query.isEmpty()) {
                // Filter degradation: when not in collectionsOnly mode and no search is active,
                // a collection with only 1 eligible track (e.g. under Favorites/Cached filter)
                // renders directly as a SingleTrack to avoid an unnecessary 1-item folder.
                if (!collectionsOnly && eligibleOrdered.size == 1) {
                    entries.add(LibraryDisplayEntry.SingleTrack(eligibleOrdered.first()))
                } else {
                    entries.add(
                        LibraryDisplayEntry.Collection(
                            buildCollectionItem(
                                key = key,
                                kind = kind,
                                allForwardTracks = allForward,
                                displayTracks = eligibleOrdered,
                                autoExpandedBySearch = false,
                                showingMatchedOnly = false,
                                precomputedTitle = derivedTitle,
                                precomputedArtist = derivedArtist,
                                precomputedBvid = fallbackBvid,
                            ),
                        ),
                    )
                }
            } else {
                val matchesCollectionMeta = derivedTitle.contains(query, ignoreCase = true) ||
                    derivedArtist.contains(query, ignoreCase = true) ||
                    (fallbackBvid.isNotEmpty() && fallbackBvid.contains(query, ignoreCase = true))

                if (matchesCollectionMeta) {
                    entries.add(
                        LibraryDisplayEntry.Collection(
                            buildCollectionItem(
                                key = key,
                                kind = kind,
                                allForwardTracks = allForward,
                                displayTracks = eligibleOrdered,
                                autoExpandedBySearch = false,
                                showingMatchedOnly = false,
                                precomputedTitle = derivedTitle,
                                precomputedArtist = derivedArtist,
                                precomputedBvid = fallbackBvid,
                            ),
                        ),
                    )
                } else {
                    val matchedParts = eligibleOrdered.filter { trackMatchesQuery(it, query) }
                    if (matchedParts.isNotEmpty()) {
                        entries.add(
                            LibraryDisplayEntry.Collection(
                                buildCollectionItem(
                                    key = key,
                                    kind = kind,
                                    allForwardTracks = allForward,
                                    displayTracks = matchedParts,
                                    autoExpandedBySearch = true,
                                    showingMatchedOnly = matchedParts.size < allForward.size,
                                    precomputedTitle = derivedTitle,
                                    precomputedArtist = derivedArtist,
                                    precomputedBvid = fallbackBvid,
                                ),
                            ),
                        )
                    }
                }
            }
        }

        // 5. Unified outer sort across SingleTrack and Collection entries.
        return sortEntries(entries, sortOrder)
    }

    /** Helper matching `BiliWaveViewModel.isTrackCachedForUi` without requiring ViewModel coupling. */
    @OptIn(UnstableApi::class)
    fun isTrackCached(track: TrackItem, cachedTrackKeys: Set<String>): Boolean {
        if (!track.localPath.isNullOrBlank()) return true
        if (track.cached) return true
        return cachedTrackKeys.contains(MediaCacheManager.cacheKeyForTrack(track))
    }

    private fun buildCollectionItem(
        key: String,
        kind: LibraryCollectionKind,
        allForwardTracks: List<TrackItem>,
        displayTracks: List<TrackItem>,
        autoExpandedBySearch: Boolean,
        showingMatchedOnly: Boolean,
        precomputedTitle: String? = null,
        precomputedArtist: String? = null,
        precomputedBvid: String? = null,
    ): LibraryCollectionItem {
        val bvid = precomputedBvid
            ?: allForwardTracks.firstNotNullOfOrNull { it.bvid.trim().takeIf(String::isNotEmpty) }.orEmpty()
        val title = precomputedTitle ?: deriveCollectionTitle(allForwardTracks, bvid)
        val artist = precomputedArtist ?: deriveCollectionArtist(allForwardTracks)
        val cover = allForwardTracks.firstNotNullOfOrNull { it.cover.trim().takeIf(String::isNotEmpty) }.orEmpty()
        val totalDurationSec = displayTracks.sumOf { it.duration.coerceAtLeast(0L) }
        val latestAddedAt = displayTracks.maxOfOrNull { it.addedAt } ?: 0L
        val totalPlayCount = displayTracks.sumOf { it.playCount.coerceAtLeast(0L) }

        return LibraryCollectionItem(
            key = key,
            kind = kind,
            bvid = bvid,
            title = title,
            artist = artist,
            cover = cover,
            tracks = displayTracks,
            totalCountInLibrary = allForwardTracks.size,
            totalDurationSec = totalDurationSec,
            latestAddedAt = latestAddedAt,
            totalPlayCount = totalPlayCount,
            autoExpandedBySearch = autoExpandedBySearch,
            showingMatchedOnly = showingMatchedOnly,
        )
    }

    private fun deriveCollectionArtist(forwardTracks: List<TrackItem>): String {
        val preferred = forwardTracks.firstNotNullOfOrNull { track ->
            track.artist.trim().takeIf { it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true) }
        }
        return preferred ?: forwardTracks.firstOrNull()?.artist?.trim().orEmpty()
    }

    private fun trackMatchesQuery(track: TrackItem, query: String): Boolean {
        return track.title.contains(query, ignoreCase = true) ||
            track.artist.contains(query, ignoreCase = true) ||
            track.album.contains(query, ignoreCase = true) ||
            track.bvid.contains(query, ignoreCase = true) ||
            (track.collectionTitle?.contains(query, ignoreCase = true) == true)
    }

    private fun sortEntries(
        entries: List<LibraryDisplayEntry>,
        sortOrder: LibrarySortOrder,
    ): List<LibraryDisplayEntry> = when (sortOrder) {
        LibrarySortOrder.ADDED_DESC -> entries.sortedByDescending { entry ->
            when (entry) {
                is LibraryDisplayEntry.SingleTrack -> entry.track.addedAt
                is LibraryDisplayEntry.Collection -> entry.collection.latestAddedAt
            }
        }
        LibrarySortOrder.PLAY_COUNT_DESC -> entries.sortedByDescending { entry ->
            when (entry) {
                is LibraryDisplayEntry.SingleTrack -> entry.track.playCount
                is LibraryDisplayEntry.Collection -> entry.collection.totalPlayCount
            }
        }
        LibrarySortOrder.TITLE_ASC -> entries.sortedBy { entry ->
            when (entry) {
                is LibraryDisplayEntry.SingleTrack -> entry.track.title.lowercase()
                is LibraryDisplayEntry.Collection -> entry.collection.title.lowercase()
            }
        }
        LibrarySortOrder.DURATION_DESC -> entries.sortedByDescending { entry ->
            when (entry) {
                is LibraryDisplayEntry.SingleTrack -> entry.track.duration
                is LibraryDisplayEntry.Collection -> entry.collection.totalDurationSec
            }
        }
    }

    private fun deriveLongestCommonPrefixTitle(titles: List<String>): String? {
        if (titles.size < 2) return null
        val first = titles.first()
        var prefixLen = first.length
        for (idx in 1 until titles.size) {
            val other = titles[idx]
            val limit = minOf(prefixLen, other.length)
            var matched = 0
            while (matched < limit && first[matched] == other[matched]) {
                matched++
            }
            prefixLen = matched
            if (prefixLen == 0) return null
        }
        var prefix = first.substring(0, prefixLen)

        // If LCP cut through the middle of an ASCII number (e.g. "Book_01" vs "Book_02" -> "Book_0"),
        // trim the split trailing ASCII digits so only intact title text remains.
        if (prefix.isNotEmpty() && prefix.last() in '0'..'9' &&
            titles.any { it.length > prefixLen && it[prefixLen] in '0'..'9' }
        ) {
            prefix = prefix.trimEnd { it in '0'..'9' }
        }

        // Align with `biliwave-core::collections::longest_common_prefix_title` (`BW-053`):
        // trim trailing episode marker, separators, trailing episode word, and final separators.
        prefix = TRAILING_EPISODE_MARKER_REGEX.replace(prefix, "")
        prefix = TRAILING_SEPARATORS_REGEX.replace(prefix, "")
        if (TRAILING_EPISODE_WORD_REGEX.containsMatchIn(prefix)) {
            prefix = TRAILING_EPISODE_WORD_REGEX.replace(prefix, "")
        }
        prefix = TRAILING_SEPARATORS_REGEX.replace(prefix, "").trim()

        return prefix.takeIf { it.codePointCount(0, it.length) >= MIN_COMMON_PREFIX_LENGTH }
    }

    private fun cleanSingleTrackTitle(rawTitle: String): String {
        val trimmed = rawTitle.trim()
        if (trimmed.isEmpty()) return ""
        val withoutPart = LEADING_PART_NOISE_REGEX.replace(trimmed, "")
        val withoutTags = CLEAN_TITLE_TAGS_REGEX.replace(withoutPart, "")
        val cleaned = EDGE_SEPARATORS_REGEX.replace(withoutTags, "").trim()
        return if (cleaned.isNotEmpty()) cleaned else trimmed
    }
}
