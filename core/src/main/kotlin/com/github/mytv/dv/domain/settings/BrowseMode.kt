package com.github.mytv.dv.domain.settings

enum class BrowseMode {
    /** 打开推荐流后直接全屏连播，按上下键连续刷视频（推荐低配投影仪）。 */
    DIRECT_FEED,
    /** 先展示多列视频封面网格，再选片全屏播放（适合高配大屏设备）。 */
    GRID_LIST,
}
