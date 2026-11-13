package com.github.mytv.dv.feature.browser

import com.github.mytv.dv.feature.library.LibraryTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserNavigationCheckpointTest {
    private val page = BrowserPageRoute(
        1,
        BrowserSection.SEARCH,
        LibraryTab.PUBLISHED,
        "原始关键词",
        "owner",
        "secure-owner",
        "昵称",
        40,
        "video-30",
        null,
        true,
    )
    private val checkpoint = BrowserNavigationCheckpoint("owner", emptyList(), emptyList(), page)

    @Test fun primitiveRoundTripPreservesRoutesWithoutMediaOrCredentials() {
        assertEquals(checkpoint, BrowserNavigationCheckpoint.decode(checkpoint.encode()!!))
        val multiple = checkpoint.copy(
            rootPages = listOf(
                page.copy(
                    pageEntryId = 2,
                    section = BrowserSection.LIVE,
                    playingVideoId = null,
                    playingLiveRoomId = "room-1",
                    isDetailVisible = false,
                ),
            ),
            previousPages = listOf(page.copy(pageEntryId = 3)),
        )
        assertEquals(multiple, BrowserNavigationCheckpoint.decode(multiple.encode()!!))
    }

    @Test fun malformedVersionIdsEnumsCountsAndDuplicatePageIdentityAreRejected() {
        val fields = checkpoint.encode()!!
        for ((index, value) in listOf(
            0 to "9",
            1 to "invalid owner",
            2 to "-1",
            3 to "10000",
            4 to "0",
            5 to "UNKNOWN",
            6 to "UNKNOWN",
            7 to "bad\nquery",
            8 to "../author",
            9 to "https://host",
            10 to "x".repeat(201),
            11 to "-1",
            12 to "bad id",
            14 to "maybe",
        )) {
            assertNull("Invalid field $index", BrowserNavigationCheckpoint.decode(fields.toMutableList().apply { this[index] = value }))
        }
        assertNull(BrowserNavigationCheckpoint.decode(fields.dropLast(1)))
        assertNull(checkpoint.copy(previousPages = listOf(page)).encode())
        assertNull(checkpoint.copy(currentPage = page.copy(playingLiveRoomId = "room")).encode())
    }

    @Test fun boundedSavingRejectsOversizedRoutesInsteadOfWritingALargeBundle() {
        assertNull(checkpoint.copy(previousPages = (2L..66L).map { page.copy(pageEntryId = it) }).encode())
        assertNull(checkpoint.copy(currentPage = page.copy(loadedItemCount = 10001)).encode())
    }

    @Test fun playingVideoIdIsCappedAt128CharsAndOtherAuthorRequiresNonBlankSecureAuthorId() {
        val maxVideoId = "v".repeat(128)
        val validMaxVideo = checkpoint.copy(currentPage = page.copy(playingVideoId = maxVideoId))
        assertEquals(validMaxVideo, BrowserNavigationCheckpoint.decode(validMaxVideo.encode()!!))

        val oversizedVideoId = "v".repeat(129)
        assertNull(checkpoint.copy(currentPage = page.copy(playingVideoId = oversizedVideoId)).encode())
        val rawOversized = validMaxVideo.encode()!!.apply { this[12] = oversizedVideoId }
        assertNull(BrowserNavigationCheckpoint.decode(rawOversized))

        // Own-account route may omit sec_uid because active session profile supplies it.
        val ownWithoutSecUid = checkpoint.copy(
            currentPage = page.copy(section = BrowserSection.LIBRARY, authorId = "owner", secureAuthorId = ""),
        )
        assertNotNull(ownWithoutSecUid.encode())

        // Other-author route must reject blank secureAuthorId.
        val otherWithoutSecUid = checkpoint.copy(
            currentPage = page.copy(section = BrowserSection.LIBRARY, authorId = "other-author", secureAuthorId = ""),
        )
        assertNull(otherWithoutSecUid.encode())
        val rawOtherWithoutSecUid = checkpoint.encode()!!.apply {
            this[5] = BrowserSection.LIBRARY.name
            this[8] = "other-author"
            this[9] = ""
        }
        assertNull(BrowserNavigationCheckpoint.decode(rawOtherWithoutSecUid))
    }
}
