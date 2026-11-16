package com.github.mytv.dv.domain.playback

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Pure-Kotlin JSON codec for persisting [RecommendationHistorySnapshot] cleanly across both
 * Android runtime and JVM unit tests without depending on Android's stubbed `org.json`.
 */
object RecommendationHistoryCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(snapshot: RecommendationHistorySnapshot): String {
        val ids = LinkedHashSet<String>(snapshot.watchedIds.size)
        for (id in snapshot.watchedIds) {
            if (InMemoryRecommendationHistoryStore.SAFE_VIDEO_ID_REGEX.matches(id)) {
                ids.add(id)
            }
        }
        InMemoryRecommendationHistoryStore.trimOldest(ids)
        val clampedOffset = snapshot.coldStartOffset
            .coerceIn(0L, InMemoryRecommendationHistoryStore.MAX_COLD_START_OFFSET)
        return buildJsonObject {
            putJsonArray("watched") {
                for (id in ids) add(id)
            }
            put("offset", clampedOffset)
        }.toString()
    }

    fun decode(raw: String): RecommendationHistorySnapshot {
        if (raw.isBlank()) return RecommendationHistorySnapshot()
        return runCatching {
            val root = json.parseToJsonElement(raw) as? JsonObject
                ?: return RecommendationHistorySnapshot()
            val ids = LinkedHashSet<String>()
            val array = root["watched"] as? JsonArray
            if (array != null) {
                for (element in array) {
                    val value = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    if (InMemoryRecommendationHistoryStore.SAFE_VIDEO_ID_REGEX.matches(value)) {
                        ids.remove(value)
                        ids.add(value)
                    }
                }
            }
            InMemoryRecommendationHistoryStore.trimOldest(ids)
            val offset = ((root["offset"] as? JsonPrimitive)?.longOrNull ?: 0L)
                .coerceIn(0L, InMemoryRecommendationHistoryStore.MAX_COLD_START_OFFSET)
            RecommendationHistorySnapshot(watchedIds = ids, coldStartOffset = offset)
        }.getOrDefault(RecommendationHistorySnapshot())
    }
}
