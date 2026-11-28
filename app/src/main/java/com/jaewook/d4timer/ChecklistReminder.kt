package com.jaewook.d4timer

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Calendar

/**
 * Optional daily notification (off by default) that nudges the user to tick the daily checklist before it resets
 * at 06:00. The checklist itself lives in the page, so this is a plain reminder, not a count.
 * Inexact on purpose: a few minutes either way doesn't matter, so no exact-alarm permission is used.
 */
object ChecklistReminder {
    private const val CHANNEL = "checklist"
    private const val ID = 950

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, ID, Intent(context, ChecklistReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        val prefs = Prefs(context)
        if (!prefs.clRemind()) { am.cancel(pending(context)); return }
        val min = prefs.clRemindMin()
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, min / 60); set(Calendar.MINUTE, min % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= System.currentTimeMillis() + 60_000) c.add(Calendar.DAY_OF_YEAR, 1)
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC, c.timeInMillis, pending(context)) }
    }

    fun show(context: Context) {
        if (!Prefs(context).clRemind()) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, Lang.t("체크리스트 알림", "Checklist reminder"), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 102, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(Lang.t("오늘 체크리스트 확인하세요", "Check today's checklist"))
            .setContentText(Lang.t("매일 체크리스트는 새벽 6시에 초기화돼요", "The daily checklist resets at 6 AM"))
            .setContentIntent(open).setAutoCancel(true).setCategory(Notification.CATEGORY_REMINDER).build())
    }
}

class ChecklistReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { ChecklistReminder.show(context) }
        ChecklistReminder.schedule(context)
    }
}
