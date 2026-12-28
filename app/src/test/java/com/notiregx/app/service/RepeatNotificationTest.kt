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
