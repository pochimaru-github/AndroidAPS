package app.aaps.plugins.sync.wear.wearintegration

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import app.aaps.core.interfaces.notifications.NotificationHolder
import javax.inject.Inject
import javax.inject.Singleton

/*
    This code replaces  following
    val alarm = Intent(context, DataLayerListenerServiceMobile::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(alarm) else context.startService(alarm)

    it fails randomly with error
    Context.startForegroundService() did not then call Service.startForeground(): ServiceRecord{e317f7e u0 info.nightscout.nsclient/info.nightscout.androidaps.services.DataLayerListenerServiceMobile}

 */
@Singleton
class DataLayerListenerServiceMobileHelper @Inject constructor(
    private val notificationHolder: NotificationHolder
) {

    fun startService(context: Context) {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
                    val binder = service as? DataLayerListenerServiceMobile.LocalBinder ?: return
                    val dataLayerListenerServiceMobile = binder.getService()
                    context.startForegroundService(Intent(context, DataLayerListenerServiceMobile::class.java))
                    dataLayerListenerServiceMobile.startForeground(notificationHolder.notificationID, notificationHolder.notification)
                } catch (_: Throwable) {
                } finally {
                    try {
                        context.unbindService(this)
                    } catch (_: Throwable) {
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
            }
        }

        try {
            context.bindService(Intent(context, DataLayerListenerServiceMobile::class.java), connection, Context.BIND_AUTO_CREATE)
        } catch (_: Throwable) {
        }
    }

    fun stopService(context: Context) {
        try {
            context.stopService(Intent(context, DataLayerListenerServiceMobile::class.java))
        } catch (_: Throwable) {
        }
    }

}
