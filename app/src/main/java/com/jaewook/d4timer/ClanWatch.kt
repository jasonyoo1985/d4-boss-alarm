package com.jaewook.d4timer

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Tells a clan leader when a waiting registration starts (or gets hidden) without any push service.
 * Only a phone whose own registration is waiting for a free slot checks the server, about every 6 hours
 * with an inexact alarm (no exact-alarm permission). Everyone else never schedules anything.
 * The notification never carries the clan's name; it can show on the lock screen. Offline means no
 * answer, and then nothing happens until the next check.
 */
object ClanWatch {
    private const val CHANNEL = "clan_watch"
    private const val EVERY = 6 * 3600 * 1000L

    private fun state(context: Context) = Clans.mineStatus(context)?.optString("state") ?: ""
    private fun waiting(s: String) = s == "예약" || s == "대기"

    private fun pending(context: Context) = PendingIntent.getBroadcast(
        context, 950, Intent(context, ClanWatchReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Keeps exactly one check pending while the registration waits, and none otherwise. */
    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        if (!waiting(state(context))) { am.cancel(pending(context)); return }
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC, System.currentTimeMillis() + EVERY, pending(context)) }
    }

    /** Blocking; call off the main thread. */
    fun check(context: Context) {
        val before = state(context)
        if (!waiting(before)) { schedule(context); return }
        Clans.refreshMine(context)
        val after = state(context)
        if (after == "노출") show(context, "클랜 홍보가 시작됐어요", "기다리던 우리 클랜 차례가 됐어요 · 클랜 탭에서 확인하세요")
        else if (after == "거절") show(context, "클랜 홍보 상태가 바뀌었어요", "클랜 탭에서 확인하세요")
        schedule(context)
    }

    private fun show(context: Context, title: String, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "클랜 홍보 알림", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 102, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(950, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build())
    }
}

class ClanWatchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val app = context.applicationContext
        Thread {
            try { runCatching { ClanWatch.check(app) } } finally { result.finish() }
        }.start()
    }
}
