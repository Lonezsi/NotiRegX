package com.notiregx.app.service

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.notiregx.app.model.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChannelMuterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pkg = "com.example.chat"
    private val channels = mutableMapOf<String, MutableList<NotificationChannel>>()
    private val updated = mutableListOf<Pair<String, String>>()
    private var failUpdates = false

    @Before
    fun setUp() {
        context.getSharedPreferences("muted_channels", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun muter() = ChannelMuter(
        context,
        { p -> channels[p]?.toList() },
        { p, ch ->
            if (failUpdates) throw SecurityException("no companion")
            updated += p to ch.id
        },
    )

    private fun channel(id: String, importance: Int) =
        NotificationChannel(id, id, importance).also { channels.getOrPut(pkg) { mutableListOf() } += it }

    @Test
    fun learnIgnoresQuietChannels() {
        channel("low", NotificationManager.IMPORTANCE_LOW)
        channel("min", NotificationManager.IMPORTANCE_MIN)
        val m = muter()
        assertNull(m.learn(pkg, "low"))
        assertNull(m.learn(pkg, "min"))
        assertNull(m.originalImportance(pkg, "low"))
        assertEquals(0, m.mutedCount)
        assertTrue(updated.isEmpty())
    }

    @Test
    fun learnMutesAlertingChannel() {
        val ch = channel("loud", NotificationManager.IMPORTANCE_DEFAULT)
        val m = muter()
        assertNull(m.learn(pkg, "loud"))
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, m.originalImportance(pkg, "loud"))
        assertEquals(NotificationManager.IMPORTANCE_LOW, ch.importance)
        assertEquals(listOf(pkg to "loud"), updated)
    }

    @Test
    fun failedLearnIsNotRecorded() {
        channel("loud", NotificationManager.IMPORTANCE_DEFAULT)
        failUpdates = true
        val m = muter()
        assertEquals(context.getString(com.notiregx.app.R.string.muter_channels_refused), m.learn(pkg, "loud"))
        assertNull(m.originalImportance(pkg, "loud"))
        assertEquals(0, m.mutedCount)
    }

    @Test
    fun failedMutePackageIsRetriedWithTheRealOriginal() {
        val ch = channel("loud", NotificationManager.IMPORTANCE_HIGH)
        failUpdates = true
        val m = muter()
        assertNotNull(m.mutePackage(pkg))
        assertEquals(0, m.mutedCount)
        failUpdates = false
        ch.importance = NotificationManager.IMPORTANCE_HIGH
        assertNull(m.mutePackage(pkg))
        assertEquals(NotificationManager.IMPORTANCE_HIGH, m.originalImportance(pkg, "loud"))
    }

    @Test
    fun randomOperationsKeepEntriesSuccessfulAndAlerting() {
        val rnd = Random(42)
        repeat(300) {
            channels.clear(); updated.clear()
            context.getSharedPreferences("muted_channels", Context.MODE_PRIVATE).edit().clear().commit()
            val ids = (0 until 4).map { "c$it" }
            ids.forEach { channel(it, rnd.nextInt(NotificationManager.IMPORTANCE_MIN, NotificationManager.IMPORTANCE_HIGH + 1)) }
            val m = muter()
            repeat(6) {
                failUpdates = rnd.nextBoolean()
                if (rnd.nextBoolean()) m.learn(pkg, ids.random(rnd)) else m.mutePackage(pkg)
                for (id in ids) {
                    val o = m.originalImportance(pkg, id) ?: continue
                    assertTrue(o >= NotificationManager.IMPORTANCE_DEFAULT)
                    assertTrue(updated.contains(pkg to id))
                }
            }
        }
    }

    private fun alertOn(importance: Int): List<String> {
        shadowOf(context.packageManager).apply {
            installPackage(android.content.pm.PackageInfo().apply { packageName = pkg; applicationInfo = android.content.pm.ApplicationInfo().also { it.packageName = pkg } })
            setApplicationIcon(pkg, android.graphics.drawable.ColorDrawable(0))
        }
        val alerter = Alerter(context)
        val n = android.app.Notification.Builder(context, "c").setSmallIcon(android.R.drawable.ic_dialog_info).build()
        val sbn = StatusBarNotification(pkg, pkg, 1, null, 1000, 1, 0, n, android.os.Process.myUserHandle(), 0L)
        alerter.alert(sbn, Notification(1, pkg, "App", "t", "x", 1000), importance)
        val nm = context.getSystemService(NotificationManager::class.java)
        return shadowOf(nm).allNotifications.map { it.channelId }
    }

    @Test
    fun alerterStaysQuietForQuietChannels() = assertTrue(alertOn(NotificationManager.IMPORTANCE_LOW).isEmpty())

    @Test
    fun alerterUsesSoundForDefault() {
        assertEquals(listOf("alerts_sound"), alertOn(NotificationManager.IMPORTANCE_DEFAULT))
    }

    @Test
    fun alerterPopsUpForHigh() {
        assertEquals(listOf("alerts_popup"), alertOn(NotificationManager.IMPORTANCE_HIGH))
    }
}
