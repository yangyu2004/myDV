package com.github.mytv.dv.testing

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.data.ApplicationServices
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException

/** Only packaged in the instrumentation APK; never enables a production endpoint override. */
class RebuildTestRunner : AndroidJUnitRunner() {
    override fun newApplication(loader: ClassLoader, className: String, context: Context): Application =
        super.newApplication(loader, EntryTestApplication::class.java.name, context)
}

@androidx.media3.common.util.UnstableApi
class EntryTestApplication : MyDvApplication() {
    @Volatile var respond: ((Interceptor.Chain) -> Response)? = null

    override fun createServices(): ApplicationServices = ApplicationServices(
        OkHttpClient.Builder().addInterceptor { chain ->
            // No fallback to a live server, including after the test has ended.
            respond?.invoke(chain) ?: throw IOException("No synthetic response configured")
        }.build(),
    )
}
