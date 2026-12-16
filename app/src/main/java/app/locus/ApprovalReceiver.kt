package app.locus

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.locus.agent.ApprovalRequest

/**
 * Approval as a notification, for when the agent works in another app and the in-app dialog is not visible.
 * Not exported; only this app's PendingIntents reach it.
 */
class ApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.getSystemService(NotificationManager::class.java).cancel(ID)
        (context.applicationContext as LocusApp).runner.respond(intent.action == ALLOW)
    }

    companion object {
        private const val CHANNEL = "approvals"
        private const val ID = 8
        private const val ALLOW = "app.locus.APPROVE"
        private const val DENY = "app.locus.DECLINE"

        fun show(context: Context, req: ApprovalRequest) {
            if (MainActivity.visible) return   // the in-app dialog is showing
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Approvals", NotificationManager.IMPORTANCE_HIGH))
            fun pi(action: String, code: Int) = PendingIntent.getBroadcast(context, code,
                Intent(context, ApprovalReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val detail = req.changes.take(3).joinToString("\n") { c -> "${c.kind}: ${c.from}${if (c.to.isNotEmpty()) " → ${c.to}" else ""}" }
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(ID, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_locus)
                .setContentTitle("Allow: ${req.summary}".take(120))
                .setContentText(detail.ifEmpty { req.summary })
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail.ifEmpty { req.summary }))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setContentIntent(open)
                .setAutoCancel(true)
                .addAction(0, "Allow", pi(ALLOW, 1))
                .addAction(0, "Deny", pi(DENY, 2))
                .build())
        }

        fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
    }
}
