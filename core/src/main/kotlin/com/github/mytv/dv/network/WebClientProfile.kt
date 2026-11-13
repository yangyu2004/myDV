package com.github.mytv.dv.network

/** Preserves the legacy o5/e common query contract while keeping it out of UI code. */
object WebClientProfile {
    const val USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8"
    const val SEC_CH_UA = "\"Not/A)Brand\";v=\"8\", \"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\""
    const val SEC_CH_UA_MOBILE = "?0"
    const val SEC_CH_UA_PLATFORM = "\"macOS\""

    fun createCommonParameters(): LinkedHashMap<String, String> = linkedMapOf(
        "device_platform" to "webapp", "aid" to "6383", "channel" to "channel_pc_web",
        "update_version_code" to "170400", "pc_client_type" to "1", "version_code" to "190500",
        "version_name" to "19.5.0", "cookie_enabled" to "true", "screen_width" to "1536",
        "screen_height" to "864", "browser_language" to "zh-CN", "browser_platform" to "MacIntel",
        "browser_name" to "Chrome", "browser_version" to "126.0.0.0", "browser_online" to "true",
        "engine_name" to "Blink", "engine_version" to "126.0.0.0", "os_name" to "Mac OS",
        "os_version" to "10_15_7", "cpu_core_num" to "24", "device_memory" to "8", "platform" to "PC",
        "downlink" to "10", "effective_type" to "4g", "round_trip_time" to "50",
    )
}
