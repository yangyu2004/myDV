package com.github.mytv.dv.feature.browser

import com.github.mytv.dv.feature.library.LibraryTab

/** Route identifiers only: no credentials, media URLs, responses or Android objects. */
internal data class BrowserPageRoute(
    val pageEntryId: Long,
    val section: BrowserSection,
    val selectedTab: LibraryTab,
    val searchQuery: String,
    val authorId: String,
    val secureAuthorId: String,
    val authorName: String,
    val loadedItemCount: Int,
    val playingVideoId: String?,
    val playingLiveRoomId: String?,
    val isDetailVisible: Boolean,
)

internal data class BrowserNavigationCheckpoint(
    val accountId: String,
    val rootPages: List<BrowserPageRoute>,
    val previousPages: List<BrowserPageRoute>,
    val currentPage: BrowserPageRoute,
) {
    /** A versioned, bounded list of primitives supported by SavedStateHandle/Bundle. */
    fun encode(): ArrayList<String>? {
        val pages = rootPages + previousPages + currentPage
        if (pages.size > MAX_SAVED_PAGES) return null
        val values = arrayListOf(VERSION, accountId, rootPages.size.toString(), previousPages.size.toString())
        pages.forEach { page ->
            values.addAll(
                listOf(
                    page.pageEntryId.toString(),
                    page.section.name,
                    page.selectedTab.name,
                    page.searchQuery,
                    page.authorId,
                    page.secureAuthorId,
                    page.authorName,
                    page.loadedItemCount.toString(),
                    page.playingVideoId.orEmpty(),
                    page.playingLiveRoomId.orEmpty(),
                    page.isDetailVisible.toString(),
                ),
            )
        }
        return values.takeIf { it.sumOf(String::length) <= MAX_SAVED_CHARACTERS && decode(it) != null }
    }

    companion object {
        private const val VERSION = "1"
        private const val PAGE_FIELD_COUNT = 11
        private const val MAX_SAVED_PAGES = 64
        private const val MAX_SAVED_CHARACTERS = 32_768
        private val identifier = Regex("[A-Za-z0-9_-]{1,256}")
        private val videoIdentifier = Regex("[A-Za-z0-9_-]{1,128}")

        fun decode(values: List<String>): BrowserNavigationCheckpoint? = runCatching {
            require(values.size in 15..(4 + MAX_SAVED_PAGES * PAGE_FIELD_COUNT))
            require(values.sumOf(String::length) <= MAX_SAVED_CHARACTERS && values[0] == VERSION)
            val accountId = values[1].also { require(it.matches(identifier)) }
            val rootCount = values[2].toInt().also { require(it in 0..4) }
            val previousCount = values[3].toInt().also { require(it in 0 until MAX_SAVED_PAGES) }
            require(values.size == 4 + (rootCount + previousCount + 1) * PAGE_FIELD_COUNT)
            val pages = values.drop(4).chunked(PAGE_FIELD_COUNT).map { fields ->
                val section = BrowserSection.valueOf(fields[1])
                val tab = LibraryTab.valueOf(fields[2])
                require(fields[3].length <= 200 && fields[3].none(Char::isISOControl))
                require(fields[4].isEmpty() || fields[4].matches(identifier))
                require(fields[5].isEmpty() || fields[5].matches(identifier))
                // Other-author routes must always carry a non-blank sec_uid so profile/works APIs can resolve them.
                require(fields[4].isEmpty() || fields[4] == accountId || fields[5].isNotBlank())
                require(fields[6].length <= 200 && fields[6].none(Char::isISOControl))
                require(fields[8].isEmpty() || fields[8].matches(videoIdentifier))
                require(fields[9].isEmpty() || fields[9].matches(identifier))
                require(fields[10] in listOf("true", "false"))
                require(fields[8].isEmpty() || fields[9].isEmpty())
                require(fields[9].isEmpty() || section == BrowserSection.LIVE)
                BrowserPageRoute(
                    fields[0].toLong().also { require(it in 1 until Long.MAX_VALUE) },
                    section,
                    tab,
                    fields[3],
                    fields[4],
                    fields[5],
                    fields[6],
                    fields[7].toInt().also { require(it in 0..10_000) },
                    fields[8].ifEmpty { null },
                    fields[9].ifEmpty { null },
                    fields[10].toBoolean(),
                )
            }
            require(pages.map { it.pageEntryId }.distinct().size == pages.size)
            require(pages.take(rootCount).map { it.section }.distinct().size == rootCount)
            BrowserNavigationCheckpoint(accountId, pages.take(rootCount), pages.drop(rootCount).dropLast(1), pages.last())
        }.getOrNull()
    }
}
