package com.biliwave.android.core

import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.LibrarySortOrder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryCollectionGrouperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun track(
        id: String,
        source: String = "bilibili",
        bvid: String = "",
        cid: Long = 100L,
        page: Int = 1,
        title: String = "Track $id",
        artist: String = "UP主",
        album: String = "",
        cover: String = "",
        duration: Long = 180L,
        favorite: Boolean = false,
        trimStart: Double = 0.0,
        trimEnd: Double = 0.0,
        playCount: Long = 0L,
        addedAt: Long = 1_000L,
        localPath: String? = null,
        cacheKey: String? = null,
        isChapter: Boolean? = null,
        cached: Boolean = false,
        collectionId: String? = null,
        collectionTitle: String? = null,
    ): TrackItem = TrackItem(
        id = id,
        source = source,
        bvid = bvid,
        cid = cid,
        page = page,
        title = title,
        artist = artist,
        album = album,
        cover = cover,
        duration = duration,
        favorite = favorite,
        trimStart = trimStart,
        trimEnd = trimEnd,
        playCount = playCount,
        addedAt = addedAt,
        localPath = localPath,
        cacheKey = cacheKey,
        isChapter = isChapter,
        cached = cached,
        collectionId = collectionId,
        collectionTitle = collectionTitle,
    )

    @Test
    fun groupKeyForTrackFollowsPriorityAndIsolatesBuckets() {
        val custom = track(
            id = "t1",
            bvid = "BV1AAA",
            isChapter = true,
            collectionId = " season_42 ",
        )
        assertEquals("col:season_42", LibraryCollectionGrouper.groupKeyForTrack(custom))

        val chapter = track(id = "t2", bvid = " BV1BBB ", isChapter = true)
        assertEquals("chapter:BV1BBB", LibraryCollectionGrouper.groupKeyForTrack(chapter))

        val multiPart = track(id = "t3", bvid = "BV1BBB", isChapter = false)
        assertEquals("bvid:BV1BBB", LibraryCollectionGrouper.groupKeyForTrack(multiPart))

        val localStandalone = track(id = "t4", source = "local", bvid = "", localPath = "/a.mp3")
        assertNull(LibraryCollectionGrouper.groupKeyForTrack(localStandalone))

        val localCustom = track(
            id = "t5",
            source = "local",
            localPath = "/b.mp3",
            collectionId = "local_book_1",
        )
        assertEquals("col:local_book_1", LibraryCollectionGrouper.groupKeyForTrack(localCustom))

        val biliNoBvid = track(id = "t6", source = "bilibili", bvid = "  ")
        assertNull(LibraryCollectionGrouper.groupKeyForTrack(biliNoBvid))
    }

    @Test
    fun groupingThresholdRequiresAtLeastTwoTracksAndSeparatesChaptersFromOriginal() {
        val singlePart = track(id = "s1", bvid = "BV1SINGLE", page = 1, title = "单曲A", addedAt = 100L)
        val originalLong = track(
            id = "orig",
            bvid = "BV1CHAP",
            page = 1,
            title = "原长视频完整版",
            isChapter = null,
            addedAt = 200L,
        )
        val ch1 = track(
            id = "c1",
            bvid = "BV1CHAP",
            page = 1,
            title = "章节一",
            trimStart = 0.0,
            isChapter = true,
            addedAt = 210L,
        )
        val ch2 = track(
            id = "c2",
            bvid = "BV1CHAP",
            page = 2,
            title = "章节二",
            trimStart = 300.0,
            isChapter = true,
            addedAt = 220L,
        )
        val all = listOf(singlePart, originalLong, ch2, ch1)

        assertTrue(LibraryCollectionGrouper.hasAnyCollections(all))
        assertFalse(LibraryCollectionGrouper.hasAnyCollections(listOf(singlePart, originalLong)))

        val entries = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            filteredTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
        )

        assertEquals(3, entries.size)
        val chapEntry = entries[0] as LibraryDisplayEntry.Collection
        assertEquals("chapter:BV1CHAP", chapEntry.key)
        assertEquals(LibraryCollectionKind.CHAPTERS, chapEntry.collection.kind)
        assertEquals(listOf("c1", "c2"), chapEntry.collection.tracks.map { it.id })

        val origEntry = entries[1] as LibraryDisplayEntry.SingleTrack
        assertEquals("orig", origEntry.track.id)

        val singleEntry = entries[2] as LibraryDisplayEntry.SingleTrack
        assertEquals("s1", singleEntry.track.id)
    }

    @Test
    fun deriveCollectionTitleRespectsFullPriorityCascade() {
        // 1. collectionTitle wins over album and LCP
        val withCollectionTitle = listOf(
            track(id = "1", bvid = "BV1", title = "三体全集 - 第1集", album = "旧专辑名", collectionTitle = " 跨BV三体合集 "),
            track(id = "2", bvid = "BV2", title = "三体全集 - 第2集", album = "旧专辑名"),
        )
        assertEquals("跨BV三体合集", LibraryCollectionGrouper.deriveCollectionTitle(withCollectionTitle, "BV1"))

        // 2. First non-blank album wins over LCP
        val withAlbum = listOf(
            track(id = "1", bvid = "BV1", title = "三体全集 - 第1集", album = ""),
            track(id = "2", bvid = "BV1", title = "三体全集 - 第2集", album = "  三体全集有声书  "),
        )
        assertEquals("三体全集有声书", LibraryCollectionGrouper.deriveCollectionTitle(withAlbum, "BV1"))

        // 3. Longest common prefix (cleaned of trailing separators & partial episode markers, len >= 4)
        val lcpSeparator = listOf(
            track(id = "1", bvid = "BV1", title = "三体全集有声书 - 红岸基地"),
            track(id = "2", bvid = "BV1", title = "三体全集有声书 - 射手与农场主"),
        )
        assertEquals("三体全集有声书", LibraryCollectionGrouper.deriveCollectionTitle(lcpSeparator, "BV1"))

        val lcpEpisodeMarker = listOf(
            track(id = "1", bvid = "BV1", title = "银河帝国基础 - 第01章"),
            track(id = "2", bvid = "BV1", title = "银河帝国基础 - 第02章"),
        )
        assertEquals("银河帝国基础", LibraryCollectionGrouper.deriveCollectionTitle(lcpEpisodeMarker, "BV1"))

        val lcpParen = listOf(
            track(id = "1", bvid = "BV1", title = "久石让武道馆（上半场）"),
            track(id = "2", bvid = "BV1", title = "久石让武道馆（下半场）"),
        )
        assertEquals("久石让武道馆", LibraryCollectionGrouper.deriveCollectionTitle(lcpParen, "BV1"))

        // 4. LCP shorter than 4 chars falls back to cleaned first forward-ordered track title
        val shortLcp = listOf(
            track(id = "1", bvid = "BV1", title = "【Hi-Res】ABC - 晴天现场"),
            track(id = "2", bvid = "BV1", title = "【Hi-Res】ABC - 稻香现场"),
        )
        // Raw LCP is "【Hi-Res】ABC - " -> len >= 4; test an actually short LCP (< 4 chars):
        assertEquals("【Hi-Res】ABC", LibraryCollectionGrouper.deriveCollectionTitle(shortLcp, "BV1"))

        val trulyShortLcp = listOf(
            track(id = "1", bvid = "BV1", title = "【无损】序章 红岸基地"),
            track(id = "2", bvid = "BV1", title = "【无损】尾声 归零者"),
        )
        // Raw LCP is "【无损】" (4 chars) -> let's test < 4 chars explicitly:
        val underFourLcp = listOf(
            track(id = "1", bvid = "BV1", title = "ABC - 第一首"),
            track(id = "2", bvid = "BV1", title = "ABC - 第二首"),
        )
        assertEquals("ABC - 第一首", LibraryCollectionGrouper.deriveCollectionTitle(underFourLcp, "BV1"))

        val cleanedFirstFallback = listOf(
            track(id = "1", bvid = "BV1", title = "【Hi-Res无损】夜航星"),
            track(id = "2", bvid = "BV1", title = "群青 Live"),
        )
        assertEquals("夜航星", LibraryCollectionGrouper.deriveCollectionTitle(cleanedFirstFallback, "BV1"))
        assertTrue(LibraryCollectionGrouper.deriveCollectionTitle(trulyShortLcp, "BV1").isNotEmpty())

        // 5. Fallback to bvid when titles are all blank
        val blankTitles = listOf(
            track(id = "1", bvid = "BV1EMPTY", title = "  "),
            track(id = "2", bvid = "BV1EMPTY", title = ""),
        )
        assertEquals("BV1EMPTY", LibraryCollectionGrouper.deriveCollectionTitle(blankTitles, "BV1EMPTY"))
    }

    @Test
    fun intraCollectionSortHandlesMultiPartChaptersAndReversePreference() {
        val p3 = track(id = "p3", bvid = "BV1BOOK", page = 3, title = "P3", cover = "cover3", addedAt = 10L)
        val p1 = track(id = "p1", bvid = "BV1BOOK", page = 1, title = "P1", cover = "cover1", artist = "朗读者甲", addedAt = 30L)
        val p2 = track(id = "p2", bvid = "BV1BOOK", page = 2, title = "P2", cover = "cover2", addedAt = 20L)
        val all = listOf(p3, p1, p2)

        val forwardEntries = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            filteredTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
        )
        val colForward = (forwardEntries.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(listOf("p1", "p2", "p3"), colForward.tracks.map { it.id })
        assertEquals("cover1", colForward.cover)
        assertEquals("朗读者甲", colForward.artist)

        // Reversed collection reverses track order but keeps canonical forward cover/artist
        val reversedEntries = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            filteredTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
            reversedCollectionKeys = setOf("bvid:BV1BOOK"),
        )
        val colReversed = (reversedEntries.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(listOf("p3", "p2", "p1"), colReversed.tracks.map { it.id })
        assertEquals("cover1", colReversed.cover)
        assertEquals("朗读者甲", colReversed.artist)

        // Chapter sort uses (trimStart ASC, page ASC)
        val chLate = track(id = "ch_late", bvid = "BV1CH", page = 1, trimStart = 600.0, isChapter = true)
        val chEarly = track(id = "ch_early", bvid = "BV1CH", page = 2, trimStart = 120.0, isChapter = true)
        val chSameStartLaterPage = track(id = "ch_tie", bvid = "BV1CH", page = 3, trimStart = 120.0, isChapter = true)
        val chEntries = LibraryCollectionGrouper.buildEntries(
            allTracks = listOf(chLate, chSameStartLaterPage, chEarly),
            filteredTracks = listOf(chLate, chSameStartLaterPage, chEarly),
            sortOrder = LibrarySortOrder.TITLE_ASC,
        )
        val chCol = (chEntries.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(listOf("ch_early", "ch_tie", "ch_late"), chCol.tracks.map { it.id })
    }

    @Test
    fun searchDistinguishesCollectionMetadataHitFromPartOnlyHit() {
        val p1 = track(id = "p1", bvid = "BV1SAN", page = 1, title = "第一章 红岸基地", artist = "喜马搬运工", album = "三体全集", favorite = true)
        val p2 = track(id = "p2", bvid = "BV1SAN", page = 2, title = "第二章 射手与农场主", artist = "喜马搬运工", album = "三体全集", favorite = false)
        val p3 = track(id = "p3", bvid = "BV1SAN", page = 3, title = "第三章 智子降临", artist = "喜马搬运工", album = "三体全集", favorite = true)
        val single = track(id = "s1", bvid = "BV1SONG", page = 1, title = "晴天", artist = "周杰伦", favorite = true)
        val all = listOf(p1, p2, p3, single)

        // 1. Query matches collection title -> keep all upstream-eligible parts, NOT showingMatchedOnly
        val byBookTitle = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
            filterTab = LibraryFilterTab.ALL,
            searchQuery = "三体",
        )
        assertEquals(1, byBookTitle.size)
        val bookCol = (byBookTitle.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(listOf("p1", "p2", "p3"), bookCol.tracks.map { it.id })
        assertFalse(bookCol.autoExpandedBySearch)
        assertFalse(bookCol.showingMatchedOnly)
        assertEquals(3, bookCol.totalCountInLibrary)

        // 2. Query matches collection artist -> keep all upstream-eligible parts under FAVORITES tab
        val byArtistFav = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
            filterTab = LibraryFilterTab.FAVORITES,
            searchQuery = "喜马",
        )
        assertEquals(1, byArtistFav.size)
        val favBookCol = (byArtistFav.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(listOf("p1", "p3"), favBookCol.tracks.map { it.id })
        assertFalse(favBookCol.autoExpandedBySearch)
        assertFalse(favBookCol.showingMatchedOnly)
        assertEquals(3, favBookCol.totalCountInLibrary)

        // 3. Query matches collection bvid -> keep all parts
        val byBvid = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
            searchQuery = "bv1san",
        )
        val bvidCol = (byBvid.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(3, bvidCol.tracks.size)
        assertFalse(bvidCol.showingMatchedOnly)

        // 4. Query matches only one part's title -> autoExpandedBySearch=true, showingMatchedOnly=true, stays Collection
        val byPartOnly = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
            searchQuery = "智子",
        )
        assertEquals(1, byPartOnly.size)
        val partCol = (byPartOnly.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(listOf("p3"), partCol.tracks.map { it.id })
        assertTrue(partCol.autoExpandedBySearch)
        assertTrue(partCol.showingMatchedOnly)
        assertEquals(3, partCol.totalCountInLibrary)
    }

    @Test
    fun filterDegradationAndCollectionsOnlyTabWorkAsSpecified() {
        val p1 = track(id = "p1", bvid = "BV1BOOK", page = 1, title = "P1", album = "有声书", favorite = true, cached = true)
        val p2 = track(id = "p2", bvid = "BV1BOOK", page = 2, title = "P2", album = "有声书", favorite = false, cached = false)
        val p3 = track(id = "p3", bvid = "BV1BOOK", page = 3, title = "P3", album = "有声书", favorite = false, cached = false)
        val singleFav = track(id = "s1", bvid = "BV1SINGLE", page = 1, title = "单曲收藏", favorite = true, cached = false)
        val all = listOf(p1, p2, p3, singleFav)

        // Under FAVORITES with blank search: only 1 track of BV1BOOK is favorite -> degrades to SingleTrack
        val favEntries = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
            filterTab = LibraryFilterTab.FAVORITES,
        )
        assertEquals(2, favEntries.size)
        assertTrue(favEntries.all { it is LibraryDisplayEntry.SingleTrack })

        // Under CACHED via cachedTrackKeys: 2 tracks cached -> stays Collection
        val cachedKeys = setOf(
            MediaCacheManager.cacheKeyForTrack(p1),
            MediaCacheManager.cacheKeyForTrack(p2),
        )
        val cachedEntries = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            sortOrder = LibrarySortOrder.ADDED_DESC,
            filterTab = LibraryFilterTab.CACHED,
            cachedTrackKeys = cachedKeys,
        )
        assertEquals(1, cachedEntries.size)
        val cachedCol = (cachedEntries.single() as LibraryDisplayEntry.Collection).collection
        assertEquals(listOf("p1", "p2"), cachedCol.tracks.map { it.id })
        assertEquals(3, cachedCol.totalCountInLibrary)

        // Under COLLECTIONS tab: standalone tracks excluded, collection never degrades even with 1 filtered track
        val colOnlyEntries = LibraryCollectionGrouper.buildEntries(
            allTracks = all,
            filteredTracks = listOf(p1, singleFav),
            sortOrder = LibrarySortOrder.ADDED_DESC,
            collectionsOnly = true,
        )
        assertEquals(1, colOnlyEntries.size)
        assertTrue(colOnlyEntries.single() is LibraryDisplayEntry.Collection)
    }

    @Test
    fun outerSortOrdersSinglesAndCollectionsConsistently() {
        val colTracks = listOf(
            track(id = "c1", bvid = "BV1COL", page = 1, title = "P1", album = "Beta合集", duration = 200L, playCount = 5L, addedAt = 100L),
            track(id = "c2", bvid = "BV1COL", page = 2, title = "P2", album = "Beta合集", duration = 250L, playCount = 7L, addedAt = 500L),
        )
        val singleA = track(id = "sa", bvid = "BV1A", page = 1, title = "alpha单曲", duration = 300L, playCount = 20L, addedAt = 300L)
        val singleZ = track(id = "sz", bvid = "BV1Z", page = 1, title = "zeta单曲", duration = 600L, playCount = 1L, addedAt = 200L)
        val all = colTracks + listOf(singleA, singleZ)

        // ADDED_DESC: col(500) > singleA(300) > singleZ(200)
        val byAdded = LibraryCollectionGrouper.buildEntries(all, all, LibrarySortOrder.ADDED_DESC)
        assertEquals(listOf("bvid:BV1COL", "track:sa", "track:sz"), byAdded.map { it.key })

        // PLAY_COUNT_DESC: singleA(20) > col(12) > singleZ(1)
        val byPlay = LibraryCollectionGrouper.buildEntries(all, all, LibrarySortOrder.PLAY_COUNT_DESC)
        assertEquals(listOf("track:sa", "bvid:BV1COL", "track:sz"), byPlay.map { it.key })

        // TITLE_ASC: alpha单曲 < beta合集 < zeta单曲
        val byTitle = LibraryCollectionGrouper.buildEntries(all, all, LibrarySortOrder.TITLE_ASC)
        assertEquals(listOf("track:sa", "bvid:BV1COL", "track:sz"), byTitle.map { it.key })

        // DURATION_DESC: singleZ(600) > col(450) > singleA(300)
        val byDuration = LibraryCollectionGrouper.buildEntries(all, all, LibrarySortOrder.DURATION_DESC)
        assertEquals(listOf("track:sz", "bvid:BV1COL", "track:sa"), byDuration.map { it.key })
    }

    @Test
    fun findCollectionForTrackReturnsNullForStandaloneAndCollectionForMember() {
        val p1 = track(id = "p1", bvid = "BV1M", page = 1, album = "合集M")
        val p2 = track(id = "p2", bvid = "BV1M", page = 2, album = "合集M")
        val solo = track(id = "solo", bvid = "BV1S", page = 1)
        val all = listOf(p2, solo, p1)

        assertNull(LibraryCollectionGrouper.findCollectionForTrack(all, solo))

        val found = LibraryCollectionGrouper.findCollectionForTrack(all, p2)
        assertNotNull(found)
        assertEquals("bvid:BV1M", found!!.key)
        assertEquals(listOf("p1", "p2"), found.tracks.map { it.id })

        val foundReversed = LibraryCollectionGrouper.findCollectionForTrack(
            allTracks = all,
            track = p1,
            reversedCollectionKeys = setOf("bvid:BV1M"),
        )
        assertEquals(listOf("p2", "p1"), foundReversed!!.tracks.map { it.id })
    }

    @Test
    fun gatewayAlbumPatchPayloadAndLocalDemoForwardImportPreserveCollectionFields() = runTest {
        // 1. UniffiCoreGateway includes album in patch payload JSON
        val patchJson = UniffiCoreGateway.buildPatchTrackPayloadJson(
            TrackPatch(title = "新标题", album = "三体有声书"),
        )
        assertTrue(patchJson.contains("\"album\":\"三体有声书\""))
        assertTrue(patchJson.contains("\"title\":\"新标题\""))

        // 2. LocalDemoCoreGateway preserves album, collectionId, collectionTitle and forward batch order
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val gateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false).apply {
            initPaths(
                tempFolder.newFolder("data_album").absolutePath,
                tempFolder.newFolder("cache_album").absolutePath,
            )
        }

        val resolved = gateway.resolveBilibiliUrl("https://www.bilibili.com/video/BV1AB411c7mD")
        assertEquals(1, resolved.size)
        assertTrue(resolved.first().album.isNotBlank())

        val imported = gateway.importTracks(
            listOf(
                TrackImportInput(
                    bvid = "BV1MULTI0001",
                    cid = 1001L,
                    page = 1,
                    title = "第一集",
                    artist = "讲书人",
                    album = "原合集名",
                    collectionId = "custom_1",
                    collectionTitle = "显式合集名",
                ),
                TrackImportInput(
                    bvid = "BV1MULTI0001",
                    cid = 1002L,
                    page = 2,
                    title = "第二集",
                    artist = "讲书人",
                    album = "原合集名",
                    collectionId = "custom_1",
                    collectionTitle = "显式合集名",
                ),
            ),
        )
        assertEquals(listOf(1, 2), imported.map { it.page })
        val snapshot = gateway.loadLibrary()
        assertEquals(listOf(1, 2), snapshot.tracks.map { it.page })
        assertEquals("原合集名", snapshot.tracks.first().album)
        assertEquals("custom_1", snapshot.tracks.first().collectionId)
        assertEquals("显式合集名", snapshot.tracks.first().collectionTitle)

        // Patch album updates stored track cleanly
        val patched = gateway.patchTrack(imported.first().id, TrackPatch(album = "重命名合集"))
        assertEquals("重命名合集", patched.album)
        assertEquals("重命名合集", gateway.loadLibrary().tracks.first { it.id == imported.first().id }.album)
    }

    @Test
    fun bw021Bw053ChapterGroupKeyUsesCacheKeyAndMatchesCoreGoldenTitleAndSortRules() {
        // 1. BW-021: Same-bvid multi-P chapter splits separate by chapter:<cacheKey> instead of colliding under chapter:<bvid>.
        val p1c1 = track(id = "p1_c1", bvid = "BV1MULTI0001", page = 1, title = "P1第一章", trimStart = 0.0, cacheKey = "tr_parent_p1", isChapter = true)
        val p1c2 = track(id = "p1_c2", bvid = "BV1MULTI0001", page = 1, title = "P1第二章", trimStart = 120.0, cacheKey = "tr_parent_p1", isChapter = true)
        val p2c1 = track(id = "p2_c1", bvid = "BV1MULTI0001", page = 2, title = "P2第一章", trimStart = 0.0, cacheKey = "tr_parent_p2", isChapter = true)
        val p2c2 = track(id = "p2_c2", bvid = "BV1MULTI0001", page = 2, title = "P2第二章", trimStart = 150.0, cacheKey = "tr_parent_p2", isChapter = true)
        assertEquals("chapter:tr_parent_p1", LibraryCollectionGrouper.groupKeyForTrack(p1c1))
        assertEquals("chapter:tr_parent_p2", LibraryCollectionGrouper.groupKeyForTrack(p2c1))

        val entries = LibraryCollectionGrouper.buildEntries(
            allTracks = listOf(p1c1, p1c2, p2c1, p2c2),
            filteredTracks = listOf(p1c1, p1c2, p2c1, p2c2),
            sortOrder = LibrarySortOrder.ADDED_DESC,
        )
        assertEquals(2, entries.size)
        assertEquals(setOf("chapter:tr_parent_p1", "chapter:tr_parent_p2"), entries.map { it.key }.toSet())

        // Legacy chapter without cacheKey still falls back to chapter:<bvid>.
        val legacy = track(id = "legacy", bvid = "BV1OLD000001", cacheKey = null, isChapter = true)
        assertEquals("chapter:BV1OLD000001", LibraryCollectionGrouper.groupKeyForTrack(legacy))

        // 2. BW-053: Core golden LCP rules — digit backtrack ("History_01" / "History_02" -> "History")
        //    and trailing episode word ("三体全集第01集" / "三体全集第02集" -> "三体全集").
        assertEquals(
            "History",
            LibraryCollectionGrouper.deriveCollectionTitle(
                listOf(
                    track(id = "h1", bvid = "BV1H", title = "History_01"),
                    track(id = "h2", bvid = "BV1H", title = "History_02"),
                ),
                "BV1H",
            ),
        )
        assertEquals(
            "三体全集",
            LibraryCollectionGrouper.deriveCollectionTitle(
                listOf(
                    track(id = "b1", bvid = "BV1B", title = "三体全集第01集"),
                    track(id = "b2", bvid = "BV1B", title = "三体全集第02集"),
                ),
                "BV1B",
            ),
        )

        // 3. BW-053: Single-track fallback title strips leading P1 / 第01集 noise.
        assertEquals(
            "晴天现场版",
            LibraryCollectionGrouper.deriveCollectionTitle(
                listOf(
                    track(id = "f1", bvid = "BV1F", title = "P1 · 【Hi-Res】晴天现场版"),
                    track(id = "f2", bvid = "BV1F", title = "完全不相关第二首"),
                ),
                "BV1F",
            ),
        )
        assertEquals(
            "夜曲",
            LibraryCollectionGrouper.deriveCollectionTitle(
                listOf(
                    track(id = "f3", bvid = "BV1F2", title = "第01集 - 夜曲"),
                    track(id = "f4", bvid = "BV1F2", title = "稻香"),
                ),
                "BV1F2",
            ),
        )

        // 4. BW-053: Reverse order never alters derived title, and multi-part sort breaks ties on trimStart before id.
        val tieLate = track(id = "a_first_id", bvid = "BV1TIE", page = 1, addedAt = 100L, trimStart = 30.0)
        val tieEarly = track(id = "z_last_id", bvid = "BV1TIE", page = 1, addedAt = 100L, trimStart = 5.0)
        val sortedTie = LibraryCollectionGrouper.sortCollectionTracks(
            listOf(tieLate, tieEarly),
            LibraryCollectionKind.MULTI_PART,
        )
        assertEquals(listOf("z_last_id", "a_first_id"), sortedTie.map { it.id })
    }
}
