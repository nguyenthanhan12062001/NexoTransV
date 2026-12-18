package com.nexo.transvideo

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.nexo.transvideo.service.AndroidPipelineLifecycleNotifier
import com.nexo.transvideo.service.DubbingPipelineService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DubbingPipelineServiceRobolectricTest {

    @Test
    fun `ensureChannels registers progress and result notification channels and posts completion and failure alerts`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        DubbingPipelineService.ensureChannels(app)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val progressChannel = nm.getNotificationChannel(DubbingPipelineService.CHANNEL_PROGRESS)
        val resultChannel = nm.getNotificationChannel(DubbingPipelineService.CHANNEL_RESULT)
        assertNotNull(progressChannel)
        assertNotNull(resultChannel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, progressChannel.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, resultChannel.importance)

        val notifier = AndroidPipelineLifecycleNotifier(app)
        notifier.onPipelineSucceeded("p1", "Demo_Video", "Xuất video thành công!")
        notifier.onPipelineFailed("p2", "Broken_Video", "Lỗi giải mã âm thanh.")

        val notifications = shadowOf(nm).allNotifications
        assertEquals(2, notifications.size)
        val titles = notifications.map { it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }
        assertTrue(titles.any { it.contains("Hoàn tất") && it.contains("Demo_Video") })
        assertTrue(titles.any { it.contains("Thất bại") && it.contains("Broken_Video") })
    }
}
