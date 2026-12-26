package dev.saveswap.app.engine

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import dev.saveswap.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The foreground service a write runs under: a quiet ongoing notification, ended through its own queue. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WriteServiceTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test
    fun showsAQuietOngoingNotificationUntilStopped() {
        assertTrue(WriteService.start(app, "Changing Eden › Zelda"))
        val controller = Robolectric.buildService(WriteService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        val service = shadowOf(controller.get())
        val notification = service.lastForegroundNotification
        assertEquals("Changing Eden › Zelda", notification.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, controller.get().foregroundServiceType)
        val channel = app.getSystemService(NotificationManager::class.java).getNotificationChannel(notification.channelId)
        assertEquals("Changes in progress", channel.name)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals(R.drawable.ic_upload_file, notification.smallIcon.resId)
        // A tap opens SaveSwap.
        val open = shadowOf(notification.contentIntent)
        assertTrue(open.isActivityIntent)
        assertEquals(app.packageName, open.savedIntent.`package` ?: open.savedIntent.component?.packageName)

        WriteService.stop(app)
        controller.get().onStartCommand(shadowOf(app).nextStartedService, 0, 2)
        assertTrue(service.isForegroundStopped)
        assertTrue(service.notificationShouldRemoved)
        assertTrue(service.isStoppedBySelf)
        assertEquals(2, service.stopSelfId)
    }

    @Test
    fun aRefusedStartEndsTheServiceAndTheWriteGoesOn() {
        WriteService.start(app, "Changing Eden › Zelda")
        val controller = Robolectric.buildService(WriteService::class.java, shadowOf(app).nextStartedService).create()
        shadowOf(controller.get()).setThrowInStartForeground(IllegalStateException("not allowed now"))
        controller.startCommand(0, 1)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertEquals(1, shadowOf(controller.get()).stopSelfId)
    }
}
