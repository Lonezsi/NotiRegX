package com.notiregx.app.service

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpdaterCacheTest {
    private lateinit var ctx: Application
    private lateinit var apk: File

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        shadowOf(ctx.packageManager).installPackage(PackageInfo().apply {
            packageName = ctx.packageName
            versionName = "1.2.3"
        })
        apk = File(ctx.cacheDir, "update.apk")
        apk.writeBytes(ByteArray(16))
    }

    @Test fun leftoverApkIsGoneAfterCheckFindsSameVersion() {
        val json = """{"tag_name":"v1.2.3","assets":[{"name":"NotiRegX.apk","browser_download_url":"https://x/a.apk"}]}"""
        val updater = Updater(ctx, { true }, { url ->
            check(url.endsWith("/releases/latest")) { "must not download: $url" }
            json.byteInputStream()
        })
        runBlocking { updater.check(force = true) }
        assertFalse(apk.exists())
        assertNull(updater.state.value.error)
        assertEquals("v1.2.3", updater.state.value.latest)
    }

    @Test fun busyIsClearedWhenCheckIsCancelled() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val updater = Updater(ctx, { true }, {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            "{}".byteInputStream()
        })
        runBlocking {
            val job = launch(Dispatchers.Default) { updater.check(force = true) }
            entered.await(5, TimeUnit.SECONDS)
            job.cancel()
            release.countDown()
            job.join()
        }
        assertFalse(updater.state.value.busy)
    }

    @Test fun leftoverApkIsGoneAfterInstallFails() {
        val updater = Updater(ctx, { true }, { error("no network") })
        updater.fail("x")
        assertFalse(apk.exists())
        assertEquals("x", updater.state.value.error)
    }
}
