package com.notiregx.app.service

import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.notiregx.app.NotiRegXApp
import com.notiregx.app.model.Rule
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A notification posted again after it went away (or after filtering was paused or resumed) is
 * decided afresh, and nothing is removed while filtering is paused. Uses the real [NotiRegXApp]
 * because the service reads its rules and settings from it; cancelling does nothing while the
 * service is unbound, so the service reports each cancelled key through `onCancel`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RepeatNotificationTest {
    private val pkg = "com.example.door"
    private lateinit var service: NotiListenerService
    private lateinit var app: NotiRegXApp
    private val cancelled = mutableListOf<String>()
    private var clock = 1_000_000L

    @Before
    fun setUp() {
        service = Robolectric.buildService(NotiListenerService::class.java).create().get()
        app = service.application as NotiRegXApp
        service.onCancel = { cancelled += it }
        service.now = { clock }
        // Let the service's own watcher start collecting before any setting changes.
        shadowOf(Looper.getMainLooper()).idle()
        app.ruleManager.save(Rule(name = "Doors", regex = "Door", packageName = pkg))
    }

    private fun sbn(text: String = "opened", title: String = "Door", id: Int = 1): StatusBarNotification {
        val n = android.app.Notification.Builder(service, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .build()
        return StatusBarNotification(pkg, pkg, id, null, 1000, 1, 0, n, android.os.Process.myUserHandle(), clock)
    }

    private fun post(s: StatusBarNotification) = service.onNotificationPosted(s, null)

    private fun swipe(s: StatusBarNotification) =
        service.onNotificationRemoved(s, null, NotificationListenerService.REASON_CANCEL)

    private val logged get() = app.ruleManager.recent.value.size

    // De-buzz without the companion link: muted channels keep their re-alert, but nothing new is muted.
    private fun muterWithChannel(): android.content.SharedPreferences {
        val channel = android.app.NotificationChannel("c", "c", android.app.NotificationManager.IMPORTANCE_HIGH)
        service.muter = ChannelMuter(service, { listOf(channel) }, { _, _ -> })
        shadowOf(service.packageManager).apply {
            installPackage(android.content.pm.PackageInfo().apply { packageName = pkg; applicationInfo = android.content.pm.ApplicationInfo().also { it.packageName = pkg } })
            setApplicationIcon(pkg, android.graphics.drawable.ColorDrawable(0))
        }
        return service.getSharedPreferences("muted_channels", android.content.Context.MODE_PRIVATE)
    }

    @Test
    fun learnedChannelStillReAlertsWithoutCompanionLink() {
        val prefs = muterWithChannel()
        prefs.edit().putString("$pkg\u0000c", "${android.app.NotificationManager.IMPORTANCE_HIGH},true").commit()
        app.companionLinked.value = false
        post(sbn(title = "Bell"))
        val nm = service.getSystemService(android.app.NotificationManager::class.java)
        assertEquals(listOf("alerts_popup"), shadowOf(nm).allNotifications.map { it.channelId })
    }

    @Test
    fun noCompanionLinkLearnsNoChannels() {
        val prefs = muterWithChannel()
        prefs.edit().clear().commit()
        app.ruleManager.save(Rule(name = "Buzz", regex = "Bell", debuzz = true))
        app.companionLinked.value = false
        post(sbn(title = "Bell"))
        assertEquals(0, prefs.all.size)
        app.companionLinked.value = true
        post(sbn(title = "Bell", id = 2))
        assertEquals(1, prefs.all.size)
    }

    @Test
    fun caughtRepeatHoursLaterIsProcessedAgain() {
        val s = sbn()
        post(s)
        assertEquals(1, logged)
        assertEquals(1, cancelled.size)
        service.onNotificationRemoved(s, null, NotificationListenerService.REASON_LISTENER_CANCEL)
        clock += 3 * 60 * 60 * 1000
        post(s)
        assertEquals(2, logged)
        assertEquals(2, cancelled.size)
    }

    @Test
    fun passingRepeatAfterSwipeIsProcessedAgain() {
        val s = sbn(title = "Garage")
        post(s)
        swipe(s)
        post(s)
        assertEquals(2, logged)
        assertEquals(0, cancelled.size)
    }

    @Test
    fun repeatRightAfterOurOwnCancelIsStillRecognised() {
        val s = sbn()
        post(s)
        service.onNotificationRemoved(s, null, NotificationListenerService.REASON_LISTENER_CANCEL)
        post(s)
        assertEquals(1, logged)
        assertEquals(2, cancelled.size)
    }

    @Test
    fun repeatLongAfterOurOwnCancelIsProcessedAgain() {
        val s = sbn()
        post(s)
        service.onNotificationRemoved(s, null, NotificationListenerService.REASON_LISTENER_CANCEL)
        clock += 6_000
        post(s)
        assertEquals(2, logged)
    }

    @Test
    fun pausedFilteringRemovesNothing() {
        post(sbn(id = 2))
        assertEquals(1, cancelled.size)
        app.settings.setFilteringEnabled(false)
        // The looper isn't idled here, so this exercises the repeat path itself, not the clearing.
        post(sbn(id = 2))
        post(sbn(id = 3))
        assertEquals(1, cancelled.size)
    }

    private fun chat(id: Int = 5): StatusBarNotification {
        val sender = androidx.core.app.Person.Builder().setName("Door").build()
        val me = androidx.core.app.Person.Builder().setName("Me").build()
        val n = androidx.core.app.NotificationCompat.Builder(service, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setStyle(androidx.core.app.NotificationCompat.MessagingStyle(me).addMessage("opened", 1000L, sender))
            .build()
        return StatusBarNotification(pkg, pkg, id, null, 1000, 1, 0, n, android.os.Process.myUserHandle(), clock)
    }

    @Test
    fun pausedFilteringKeepsCaughtConversation() {
        post(chat())
        assertEquals(1, cancelled.size)
        app.settings.setFilteringEnabled(false)
        // The looper isn't idled: this is the repost path with nothing new in the conversation.
        post(chat())
        assertEquals(1, cancelled.size)
    }

    @Test
    fun togglingFilteringForgetsEarlierDecisions() {
        app.settings.setFilteringEnabled(false)
        shadowOf(Looper.getMainLooper()).idle()
        val s = sbn()
        post(s)
        assertEquals(0, cancelled.size)
        app.settings.setFilteringEnabled(true)
        shadowOf(Looper.getMainLooper()).idle()
        post(s)
        assertEquals(1, cancelled.size)
    }
}
