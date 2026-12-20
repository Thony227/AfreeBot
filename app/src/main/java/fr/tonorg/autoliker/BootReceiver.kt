package fr.tonorg.autoliker

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Reprise automatique après redémarrage.
 *
 * Android relance lui-même un service d'accessibilité resté activé : [BotService.onServiceConnected]
 * recharge alors la configuration et redémarre le cycle. Ce récepteur journalise le redémarrage,
 * remet l'état "pause manuelle" à zéro et, si le service n'est plus activé dans les réglages
 * (désactivé par le système ou par l'utilisateur), affiche une notification pour le réactiver.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != "android.intent.action.QUICKBOOT_POWERON") return

        BotConfig.load(context)
        BotConfig.paused = false
        Logger.init(context)

        val enabled = isServiceEnabled(context)
        Logger.log("boot", null, null, 0, "redémarrage détecté, service activé=$enabled")
        if (!enabled) remindToEnable(context)
    }

    private fun isServiceEnabled(context: Context): Boolean {
        val setting = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return setting.contains("${context.packageName}/")
    }

    private fun remindToEnable(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        BotService.ensureChannel(context)
        val settings = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            context, 2, settings, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, "autoliker_status")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Ermite Kyubi : service désactivé")
            .setContentText("Touchez pour le réactiver dans les réglages d'accessibilité.")
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(BotService.NOTIF_ID + 1, notification)
    }
}
