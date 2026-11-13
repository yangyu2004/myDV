package com.github.mytv.dv.network

import com.github.mytv.dv.network.dto.ApiResponseDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class ApiResponseDecoderTest {
    private val decoder = ApiResponseDecoder()
    private fun parse(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun `video response maps legacy field names and ignores new fields`() {
        val page = decoder.decodeVideoPage(parse("""{
          "status_code":0,"has_more":1,"max_cursor":42,"new_field":"ignored",
          "aweme_list":[{"aweme_id":"v1","desc":"sample","create_time":1700000000,
            "video":{"play_addr":{"url_list":["https://example.test/video"]},
              "bit_rate":[{"gear_name":"h264_720","play_addr":{"url_list":["https://example.test/720"]}}],
              "cover":{"url_list":["https://example.test/cover"]},"duration":1234},
            "author":{"uid":"u1","sec_uid":"s1","nickname":"test","total_favorited":12},
            "statistics":{"digg_count":24,"collect_count":6}}]}
        """))
        assertTrue(page.hasMore)
        assertEquals(42, page.nextCursor)
        val item = page.items.single()
        assertEquals("v1", item.videoId)
        assertEquals("sample", item.description)
        assertEquals(1234, item.video!!.durationMillis)
        assertEquals("h264_720", item.video.bitRates.single().gearName)
        assertEquals(12, item.author!!.receivedLikeCount)
        assertEquals(24, item.statistics.likeCount)
    }

    @Test fun `h264 play address is preferred over default hevc address`() {
        val page = decoder.decodeVideoPage(parse("""{
          "status_code":0,"has_more":0,"max_cursor":0,
          "aweme_list":[{"aweme_id":"v-hevc","desc":"hevc",
            "video":{
              "play_addr":{"url_list":["https://example.test/hevc-master.m3u8"]},
              "play_addr_h264":{"url_list":["https://example.test/h264.mp4"]},
              "bit_rate":[
                {"gear_name":"720p","play_addr":{"url_list":["https://example.test/hevc-720.mp4"]},
                 "play_addr_h264":{"url_list":["https://example.test/h264-720.mp4"]}}
              ]}}]}
        """))
        val media = page.items.single().video!!
        assertEquals("https://example.test/h264.mp4", media.playAddress!!.urlList.single())
        assertEquals("https://example.test/h264.mp4", media.playAddressH264!!.urlList.single())
        assertEquals("https://example.test/hevc-master.m3u8", media.playAddressHevc!!.urlList.single())
        val firstBitRate = media.bitRates.single()
        assertEquals("https://example.test/h264-720.mp4", firstBitRate.playAddress!!.urlList.single())
        assertEquals("https://example.test/h264-720.mp4", firstBitRate.playAddressH264!!.urlList.single())
        assertEquals("https://example.test/hevc-720.mp4", firstBitRate.playAddressHevc!!.urlList.single())
    }

    @Test fun `bytevc1 bitrate entry populates hevc address separately`() {
        val page = decoder.decodeVideoPage(parse("""{
          "status_code":0,"has_more":0,"max_cursor":0,
          "aweme_list":[{"aweme_id":"v-bytevc1","desc":"dual",
            "video":{
              "bit_rate":[
                {"gear_name":"normal_1080_0","is_bytevc1":1,"play_addr":{"url_list":["https://example.test/hevc-1080.mp4"]}},
                {"gear_name":"h264_1080_0","is_bytevc1":0,"play_addr":{"url_list":["https://example.test/h264-1080.mp4"]}}
              ]}}]}
        """))
        val media = page.items.single().video!!
        assertEquals(2, media.bitRates.size)
        assertEquals("https://example.test/hevc-1080.mp4", media.bitRates[0].playAddressHevc!!.urlList.single())
        assertNull(media.bitRates[0].playAddressH264)
        assertEquals("https://example.test/h264-1080.mp4", media.bitRates[1].playAddressH264!!.urlList.single())
        assertNull(media.bitRates[1].playAddressHevc)
    }

    @Test fun `hevc address is kept when no h264 variant exists`() {
        val page = decoder.decodeVideoPage(parse("""{
          "status_code":0,"has_more":0,"max_cursor":0,
          "aweme_list":[{"aweme_id":"v-only-hevc",
            "video":{"play_addr":{"url_list":["https://example.test/hevc.mp4"]}}}]}
        """))
        assertEquals("https://example.test/hevc.mp4", page.items.single().video!!.playAddress!!.urlList.single())
    }

    @Test fun `empty lists and boolean pagination are accepted`() {
        val page = decoder.decodeVideoPage(parse("""{"aweme_list":null,"has_more":false,"max_cursor":0}"""))
        assertTrue(page.items.isEmpty())
        assertFalse(page.hasMore)
    }

    @Test fun `following uses offset and profile maps counts`() {
        val page = decoder.decodeFollowingPage(parse("""{"followings":[{"uid":"u","sec_uid":"s","nickname":"test","follower_count":7}],"offset":20,"has_more":true}"""))
        assertEquals(20, page.nextCursor)
        assertEquals(7, page.items.single().followerCount)
        val user = decoder.decodeUser(parse("""{"user":{"uid":"u","sec_uid":"s","nickname":"test"}}"""))
        assertEquals("s", user.secureUserId)
    }

    @Test fun `dirty entries are isolated while valid items and terminal negative cursor succeed`() {
        val page = decoder.decodeVideoPage(parse("""{
          "status_code":0,"has_more":0,"max_cursor":"-1",
          "aweme_list":[
            {"desc":"synthetic-secret"},
            {"aweme_id":""},
            "malformed-card",
            {"aweme_id":7390001,"desc":null,"create_time":"1700000000",
             "author":{"uid":"u1","sec_uid":"s1","nickname":null,"follower_count":"99"},
             "statistics":{"digg_count":"24","collect_count":null}}
          ]
        }"""))
        assertFalse(page.hasMore)
        assertEquals(0L, page.nextCursor)
        val item = page.items.single()
        assertEquals("7390001", item.videoId)
        assertEquals("", item.description)
        assertEquals("", item.author!!.nickname)
        assertEquals(99L, item.author.followerCount)
        assertEquals(24L, item.statistics.likeCount)
    }

    @Test fun `lenient flags and numeric 64 bit live room identifiers are decoded`() {
        val page = decoder.decodeVideoPage(parse("""{"aweme_list":[{"aweme_id":"v1"}],"has_more":2,"max_cursor":"15"}"""))
        assertTrue(page.hasMore)
        assertEquals(15L, page.nextCursor)
        val stringFlagPage = decoder.decodeVideoPage(parse("""{"aweme_list":[{"aweme_id":"v2"}],"has_more":"1","max_cursor":20}"""))
        assertTrue(stringFlagPage.hasMore)

        val rooms = decoder.decodeLiveRooms(parse("""{
          "data":{"data":[
            {"room":{"room_id":0,"room_id_str":""}},
            "invalid-room-entry",
            {"room":{"room_id":7391827391827391827,"title":null,"status":"2",
              "owner":{"uid":"","sec_uid":""},
              "stream_url":{"hls_pull_url_map":{"HD1":"https://pull.douyincdn.com/live.m3u8","BAD":null}}}},
            {"room":{"room_id":123,"room_id_str":"7391827391827399999","title":"fallback str","status":2}}
          ]}
        }"""))
        assertEquals(listOf("7391827391827391827", "7391827391827399999"), rooms.map { it.roomId })
        assertNull(rooms.first().owner)
        assertEquals(mapOf("HD1" to "https://pull.douyincdn.com/live.m3u8"), rooms.first().hlsStreams)
    }

    @Test fun `invalid detail or active negative cursor fails without reflecting response contents`() {
        listOf(
            """{"has_more":true,"max_cursor":-1,"extra":"synthetic-secret"}""",
            """{"has_more":true,"cursor":-1,"extra":"synthetic-secret"}""",
            """{"aweme_list":"synthetic-secret"}""",
        ).forEach {
            val error = assertFailsWith<ApiException.InvalidResponse> { decoder.decodeVideoPage(parse(it)) }
            assertFalse(error.toString().contains("synthetic-secret"))
            assertNull(error.cause)
        }
        listOf(
            """{"aweme_detail":null,"extra":"synthetic-secret"}""",
            """{"aweme_detail":{"aweme_id":"","desc":"synthetic-secret"}}""",
        ).forEach {
            val error = assertFailsWith<ApiException.InvalidResponse> { decoder.decodeVideoDetail(parse(it)) }
            assertFalse(error.toString().contains("synthetic-secret"))
            assertNull(error.cause)
        }
    }

    @Test fun `collection response uses cursor when max_cursor is absent`() {
        val page = decoder.decodeVideoPage(parse("""{
          "status_code":0,"has_more":1,"cursor":1700000000000001,
          "aweme_list":[{"aweme_id":"collect-1","desc":"collected","video":{"play_addr":{"url_list":["https://example.test/c1.mp4"]}}}]
        }"""))
        assertTrue(page.hasMore)
        assertEquals(1700000000000001L, page.nextCursor)
        assertEquals("collect-1", page.items.single().videoId)
    }

    @Test fun `recommendations preserve hasMore across live-only batches and support cards fallback`() {
        val liveOnlyBatch = decoder.decodeRecommendations(parse("""{
          "status_code":0,"has_more":1,
          "aweme_list":[{"aweme_id":"live-card","aweme_type":101,"video":null}]
        }"""), 0)
        assertTrue(liveOnlyBatch.items.isEmpty())
        assertEquals(1L, liveOnlyBatch.nextCursor)
        assertTrue(liveOnlyBatch.hasMore)

        val cardsLiveOnly = decoder.decodeRecommendations(parse("""{
          "status_code":0,"has_more":1,
          "cards":[{"type":101,"cell_room":{"rawdata":"{}"}}]
        }"""), 1)
        assertTrue(cardsLiveOnly.items.isEmpty())
        assertEquals(2L, cardsLiveOnly.nextCursor)
        assertTrue(cardsLiveOnly.hasMore)

        val emptyBatch = decoder.decodeRecommendations(parse("""{"status_code":0,"has_more":1,"aweme_list":[]}"""), 2)
        assertTrue(emptyBatch.items.isEmpty())
        assertFalse(emptyBatch.hasMore)

        val cardsBatch = decoder.decodeRecommendations(parse("""{
          "status_code":0,"has_more":1,
          "cards":[
            {"aweme":"{\"aweme_id\":\"card-str\",\"video\":{\"play_addr\":{\"url_list\":[\"https://example.test/s.mp4\"]}}}"},
            {"aweme":{"aweme_id":"card-obj","video":{"play_addr":null,"bit_rate":[{"gear_name":"normal_720","play_addr":{"url_list":["https://example.test/o.mp4"]}}]}}},
            {"aweme":{"aweme_id":"album-card","aweme_type":68,"video":{"play_addr":{"url_list":["https://example.test/music.mp3"]}}}}
          ]
        }"""), 3)
        assertEquals(listOf("card-str", "card-obj"), cardsBatch.items.map { it.videoId })
        assertEquals(4L, cardsBatch.nextCursor)
        assertTrue(cardsBatch.hasMore)
    }

    @Test fun `webcast live rooms map id_str and owner id_str and search suggestions map sug_list`() {
        val rooms = decoder.decodeLiveRooms(parse("""{
          "status_code":0,
          "data":{"data":[
            {"web_rid":"888001","room":{"id_str":"7399000000000000001","title":"live-title","status":2,"user_count_str":"123",
              "owner":{"id_str":"10001","sec_uid":"sec-owner-1","nickname":"streamer-1","avatar_thumb":{"url_list":["https://example.test/avatar.jpg"]}},
              "stream_url":{"hls_pull_url_map":{"FULL_HD1":"https://pull.douyincdn.com/live/hd.m3u8"}}}}
          ]}
        }"""))
        val room = rooms.single()
        assertEquals("7399000000000000001", room.roomId)
        assertEquals("10001", room.owner?.userId)
        assertEquals("streamer-1", room.owner?.nickname)
        assertEquals("https://pull.douyincdn.com/live/hd.m3u8", room.hlsStreams["FULL_HD1"])

        val suggestions = decoder.decodeSearchSuggestions(parse("""{
          "status_code":0,
          "sug_list":[{"content":"美食教程"},{"content":"美食探店"},{"content":"美食教程"}]
        }"""))
        assertEquals(listOf("美食教程", "美食探店"), suggestions)
    }

    @Test fun `interaction flags decode numeric and boolean variants and demote slow p11 image hosts`() {
        val page = decoder.decodeVideoPage(parse("""{
          "status_code":0,"has_more":0,"max_cursor":0,
          "aweme_list":[
            {"aweme_id":"v-int","user_digged":1,"collect_stat":1,
              "video":{"play_addr":{"url_list":["https://example.test/v1.mp4"]},
                "cover":{"url_list":[
                  "https://p11-pc-sign.douyinpic.com/cover-slow.webp",
                  "http://p3-pc-sign.douyinpic.com/cover-http.webp",
                  "https://p3-pc-sign.douyinpic.com/cover-fast-1.webp",
                  "https://p9-pc-sign.douyinpic.com/cover-fast-2.webp"
                ]}},
              "author":{"uid":"u1","sec_uid":"s1","nickname":"followed-author","follow_status":2,
                "avatar_medium":{"url_list":[
                  "https://p11-sign.douyinpic.com/avatar-slow.jpeg",
                  "https://p26-sign.douyinpic.com/avatar-fast.jpeg"
                ]}}},
            {"aweme_id":"v-bool","user_digged":true,"collect_stat":false,
              "author":{"uid":"u2","sec_uid":"s2","nickname":"unfollowed-author","follow_status":0}},
            {"aweme_id":"v-str-neg","user_digged":"0","collect_stat":-1,
              "author":{"uid":"u3","sec_uid":"s3","nickname":"single-follow","follow_status":"1"}}
          ]
        }"""))

        assertEquals(3, page.items.size)
        val first = page.items[0]
        assertTrue(first.isLiked)
        assertTrue(first.isCollected)
        assertTrue(first.author!!.isFollowed)
        assertEquals(
            listOf(
                "https://p3-pc-sign.douyinpic.com/cover-fast-1.webp",
                "https://p9-pc-sign.douyinpic.com/cover-fast-2.webp",
                "https://p11-pc-sign.douyinpic.com/cover-slow.webp",
                "http://p3-pc-sign.douyinpic.com/cover-http.webp",
            ),
            first.video!!.coverUrls,
        )
        assertEquals(
            listOf(
                "https://p26-sign.douyinpic.com/avatar-fast.jpeg",
                "https://p11-sign.douyinpic.com/avatar-slow.jpeg",
            ),
            first.author.avatarUrls,
        )

        val second = page.items[1]
        assertTrue(second.isLiked)
        assertFalse(second.isCollected)
        assertFalse(second.author!!.isFollowed)

        val third = page.items[2]
        assertFalse(third.isLiked)
        assertFalse(third.isCollected)
        assertTrue(third.author!!.isFollowed)
    }
}
