package com.github.mytv.dv.domain.update

object ProjectLinks {
    const val REPOSITORY_OWNER = "yangyu2004"
    const val REPOSITORY_NAME = "myDV"
    const val PROJECT_URL = "https://github.com/yangyu2004/myDV"
    const val UPSTREAM_URL = "https://github.com/mytv-android/myDV"
    const val RELEASES_URL = "$PROJECT_URL/releases"
}

/** A repository publication is not proof that its APK can replace the installed application. */
data class RepositoryRelease(val tagName: String, val title: String, val notes: String, val pageUrl: String)
