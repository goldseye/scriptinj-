package ai.venice.goldeneyes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Clears temp root state after the headset restarts. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            TempRoot.resetOnBoot(ctx.applicationContext)
        }
    }
}
