package com.example

import android.app.Application
import android.content.ComponentName
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.worker.UploadService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class UploadServiceTest {
    @Test fun uploadIsPrivateAndIndependentOfTask() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val component = ComponentName(app, UploadService::class.java)
        val info = app.packageManager.getServiceInfo(component, 0)
        assertFalse(info.exported)
        assertEquals(0, info.flags and ServiceInfo.FLAG_STOP_WITH_TASK)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, info.foregroundServiceType)
    }

    @Test fun serviceReceivesBothFilesAndDestinationWithoutActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val items = listOf(Uri.parse("content://media/1"), Uri.parse("content://media/2"))
        assertTrue(UploadService.start(app, "home", false, items))
        val intent = shadowOf(app).nextStartedService
        assertEquals("home", intent.getStringExtra("key"))
        assertEquals(items, (0..1).map { intent.clipData!!.getItemAt(it).uri })
        assertFalse(intent.getBooleanExtra("automatic", true))
    }
}
