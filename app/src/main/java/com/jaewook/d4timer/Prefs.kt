package com.jaewook.d4timer

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("d4timer", Context.MODE_PRIVATE)

    fun isOn(e: GameEvent) = sp.getBoolean("on_${e.key}", e.defaultOn)
    fun setOn(e: GameEvent, on: Boolean) {
        val was = isOn(e)
        val ed = sp.edit().putBoolean("on_${e.key}", on)
        // Remember when it was turned off so a reminder can come a few days later (see OffReminder)
        if (!on && was) ed.putLong("off_since_${e.key}", System.currentTimeMillis()).remove("off_notified_${e.key}")
        if (on) ed.remove("off_since_${e.key}")
        ed.apply()
    }
    fun offSince(e: GameEvent) = sp.getLong("off_since_${e.key}", 0L)
    fun offNotified(e: GameEvent) = sp.getBoolean("off_notified_${e.key}", false)
    fun setOffNotified(e: GameEvent) = sp.edit().putBoolean("off_notified_${e.key}", true).apply()

    /** Minutes before the start to ring, earliest first; up to [MAX_LEADS] alerts per event. */
    fun leads(e: GameEvent): List<Int> {
        val saved = sp.getString("leads_${e.key}", null)?.split(",")?.mapNotNull { it.toIntOrNull() }
        val list = if (saved.isNullOrEmpty()) listOf(sp.getInt("lead_${e.key}", 5)) else saved
        return list.distinct().sortedDescending().take(MAX_LEADS)
    }
    fun setLeads(e: GameEvent, mins: List<Int>) =
        sp.edit().putString("leads_${e.key}", mins.distinct().sortedDescending().take(MAX_LEADS).joinToString(",")).apply()
    /** The earliest alert. */
    fun lead(e: GameEvent) = leads(e).first()

    /** null = phone's default alarm sound, [SILENT] = no sound, otherwise a ringtone URI. */
    fun sound(e: GameEvent): String? = sp.getString("sound_${e.key}", null)
    fun setSound(e: GameEvent, uri: String?) = sp.edit().putString("sound_${e.key}", uri).apply()

    // Notification channels can't change their sound, so each pick gets a new channel id
    fun channelVersion(e: GameEvent) = sp.getInt("chver_${e.key}", 0)
    fun bumpChannelVersion(e: GameEvent) = sp.edit().putInt("chver_${e.key}", channelVersion(e) + 1).apply()

    /** A start time the user set from the in-game map; any start on the cycle works as the anchor. */
    fun hasCustomAnchor(e: GameEvent) = sp.contains("anchor_${e.key}")
    fun setAnchor(e: GameEvent, epochMs: Long) = sp.edit().putLong("anchor_${e.key}", epochMs).apply()
    fun resetAnchor(e: GameEvent) = sp.edit().remove("anchor_${e.key}").apply()

    /** The event with the user's correction applied, else the last online sync, else the built-in anchor. */
    fun effective(e: GameEvent): GameEvent {
        val base = override(e) ?: e.copy(anchor = sp.getLong("sync_anchor_${e.key}", e.anchor))
        return base.copy(anchor = sp.getLong("anchor_${e.key}", base.anchor))
    }

    /** season.json from GitHub (season info, plus an optional hand-edited schedule override). */
    fun remoteConfig(): String = sp.getString("remote_cfg", "") ?: ""
    fun setRemoteConfig(json: String) = sp.edit().putString("remote_cfg", json).apply()
    /** Feedback the user wrote, newest last, with send state and any reply; see [Feedback]. */
    fun feedback(): org.json.JSONArray = runCatching { org.json.JSONArray(sp.getString("feedback", "[]")) }.getOrDefault(org.json.JSONArray())
    fun setFeedback(list: org.json.JSONArray) = sp.edit().putString("feedback", list.toString()).apply()

    /** The version whose "what's new" sheet was already shown. */
    fun newsSeen(): String = sp.getString("news_seen", "") ?: ""
    fun setNewsSeen(version: String) = sp.edit().putString("news_seen", version).apply()
    /** versionCode last shown in "what's new" (0 = never recorded); a higher running code means the app was just updated. */
    fun lastSeenCode(): Int = sp.getInt("last_seen_code", 0)
    fun setLastSeenCode(code: Int) = sp.edit().putInt("last_seen_code", code).apply()
    /** "Later" on the update sheet: hidden for that version code until the next day. */
    fun updateLaterToday(code: Int) =
        sp.getInt("update_later_code", 0) == code && sp.getLong("update_later_day", -1) == java.time.LocalDate.now().toEpochDay()
    fun setUpdateLater(code: Int) = sp.edit().putInt("update_later_code", code)
        .putLong("update_later_day", java.time.LocalDate.now().toEpochDay()).apply()

    /** The running season. season.json may carry "next"; once its start time has passed it takes over, no app update needed. */
    fun remoteSeason(): org.json.JSONObject? = runCatching {
        val cfg = org.json.JSONObject(remoteConfig())
        val cur = cfg.getJSONObject("season")
        val nxt = cfg.optJSONObject("next")
        val start = nxt?.optString("start")?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        val s = if (nxt != null && nxt.has("no") && start != null && System.currentTimeMillis() >= start) nxt else cur
        // "confirmed": true means the end date is official, so drop the estimate mark
        if (s.optBoolean("confirmed", false)) s.put("estimate", false)
        s
    }.getOrNull()

    /** {"boss": {"anchor": "2026-10-21T13:00:00Z", "periodMin": 210, "durationMin": 15}} in season.json "schedule". */
    private fun override(e: GameEvent): GameEvent? = runCatching {
        val o = org.json.JSONObject(remoteConfig()).getJSONObject("schedule").getJSONObject(e.key)
        val period = o.getLong("periodMin") * MIN
        val duration = o.optLong("durationMin", e.duration / MIN) * MIN
        require(period >= 10 * MIN && duration in MIN..period)
        e.copy(anchor = java.time.Instant.parse(o.getString("anchor")).toEpochMilli(), period = period, duration = duration)
    }.getOrNull()

    // Online sync
    fun setSyncAnchor(e: GameEvent, epochMs: Long) = sp.edit().putLong("sync_anchor_${e.key}", epochMs).apply()
    fun hasSyncAnchor(e: GameEvent) = sp.contains("sync_anchor_${e.key}")
    fun bossList(): String = sp.getString("boss_list", "[]") ?: "[]"
    fun setBossList(json: String) = sp.edit().putString("boss_list", json).apply()
    fun syncRaw(): String = sp.getString("sync_raw", "") ?: ""
    fun setSyncRaw(text: String) = sp.edit().putString("sync_raw", text).apply()
    fun syncOk() = sp.getBoolean("sync_ok", false)
    fun syncMessage(): String = sp.getString("sync_msg", "") ?: ""
    fun syncTime() = sp.getLong("sync_time", 0L)
    fun setSyncResult(ok: Boolean, message: String) = sp.edit()
        .putBoolean("sync_ok", ok).putString("sync_msg", message).putLong("sync_time", System.currentTimeMillis()).apply()

    /** true = keep ringing until the user stops it, false = ring once. */
    fun repeat(e: GameEvent) = sp.getBoolean("repeat_${e.key}", e.key == "boss")
    fun setRepeat(e: GameEvent, on: Boolean) = sp.edit().putBoolean("repeat_${e.key}", on).apply()

    // Quiet hours: minutes from local midnight; the window may cross midnight
    fun quietOn() = sp.getBoolean("quiet_on", false)
    fun quietStart() = sp.getInt("quiet_start", 0)
    fun quietEnd() = sp.getInt("quiet_end", 8 * 60)
    fun setQuiet(on: Boolean, start: Int, end: Int) =
        sp.edit().putBoolean("quiet_on", on).putInt("quiet_start", start).putInt("quiet_end", end).apply()

    /** Whether quiet hours apply to this event (all events by default). */
    fun quietFor(e: GameEvent) = sp.getBoolean("quiet_ev_${e.key}", true)
    fun setQuietFor(e: GameEvent, on: Boolean) = sp.edit().putBoolean("quiet_ev_${e.key}", on).apply()

    /** Weekdays the quiet hours apply to: bit 0 = Monday .. bit 6 = Sunday (all by default). */
    fun quietDays() = sp.getInt("quiet_days", 127)
    fun setQuietDays(mask: Int) = sp.edit().putInt("quiet_days", mask and 127).apply()

    /** "Mute today": no alarm rings until this time (next 06:00). 0 = off. */
    fun muteUntil() = sp.getLong("mute_until", 0L)
    fun setMuteUntil(t: Long) = sp.edit().putLong("mute_until", t).apply()
    fun mutedNow() = muteUntil() > System.currentTimeMillis()

    /** Daily checklist reminder (off by default), minutes from midnight. */
    fun clRemind() = sp.getBoolean("cl_remind", false)
    fun clRemindMin() = sp.getInt("cl_remind_min", 21 * 60)
    fun setClRemind(on: Boolean, min: Int) = sp.edit().putBoolean("cl_remind", on).putInt("cl_remind_min", min).apply()

    fun isQuiet(time: Long, e: GameEvent? = null): Boolean {
        if (!quietOn()) return false
        if (e != null && !quietFor(e)) return false
        val s = quietStart()
        val e = quietEnd()
        if (s == e) return false
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = time }
        val m = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        val inWin = if (s < e) m in s until e else m >= s || m < e
        if (!inWin) return false
        // The part of a night window after midnight belongs to the day it started on
        var dow = cal.get(java.util.Calendar.DAY_OF_WEEK) // Sunday = 1
        if (s > e && m < e) dow = if (dow == 1) 7 else dow - 1
        val bit = (dow + 5) % 7 // Monday = 0 .. Sunday = 6
        return quietDays() and (1 shl bit) != 0
    }

    /** Stay silent while the phone's Do Not Disturb is on (see [AlarmReceiver.phoneDnd]). */
    /** The ringing starts quiet and rises to full over a few seconds, so it doesn't startle; on by default. */
    /** Rating prompt: asked at most once, after a week of use and several opens. */
    fun noteOpen(): Int {
        if (sp.getLong("first_open", 0L) == 0L) sp.edit().putLong("first_open", System.currentTimeMillis()).apply()
        val n = sp.getInt("opens", 0) + 1
        sp.edit().putInt("opens", n).apply()
        return n
    }
    fun firstOpen() = sp.getLong("first_open", System.currentTimeMillis())
    fun reviewAsked() = sp.getBoolean("review_asked", false)
    fun setReviewAsked() = sp.edit().putBoolean("review_asked", true).apply()
    fun lang() = sp.getString("lang", "auto") ?: "auto"
    fun lastRing(): Long = sp.getLong("last_ring", 0L)
    fun lastRingKey(): String = sp.getString("last_ring_key", "") ?: ""
    fun setLastRing(key: String, at: Long) = sp.edit().putLong("last_ring", at).putString("last_ring_key", key).apply()
    fun setLang(v: String) = sp.edit().putString("lang", v).apply()
    fun rampUp() = sp.getBoolean("ramp_up", true)
    fun setRampUp(on: Boolean) = sp.edit().putBoolean("ramp_up", on).apply()
    fun followDnd() = sp.getBoolean("follow_dnd", false)
    fun setFollowDnd(on: Boolean) = sp.edit().putBoolean("follow_dnd", on).apply()

    /** Notify 7 and 1 day before the season ends; see [SeasonReminder]. */
    fun seasonRemind() = sp.getBoolean("season_remind", true)
    fun setSeasonRemind(on: Boolean) = sp.edit().putBoolean("season_remind", on).apply()

    /** Ring only while the app is still in the recent apps list. */
    fun onlyOpen() = sp.getBoolean("only_open", false)
    fun setOnlyOpen(on: Boolean) = sp.edit().putBoolean("only_open", on).apply()

    /** Alarm volume in percent used while this event rings; -1 keeps the phone's alarm volume. */
    fun alarmVolume(e: GameEvent) = sp.getInt("alarm_vol_${e.key}", -1)
    fun setAlarmVolume(e: GameEvent, v: Int) = sp.edit().putInt("alarm_vol_${e.key}", v).apply()

    /** The last good clan list from the sheet; see [Clans]. Empty until the feature is set up. */
    fun clans(): String = sp.getString("clans", "") ?: ""
    fun setClans(json: String) = sp.edit().putString("clans", json).apply()

    /** Which approved clan is shown this time; the clans take turns. */
    fun clanTurn() = sp.getInt("clan_turn", 0)
    fun setClanTurn(n: Int) = sp.edit().putInt("clan_turn", n).apply()

    /** This phone's secret for the clan it registered, so only it can change that clan. */
    fun clanToken(): String = sp.getString("clan_token", "") ?: ""
    fun setClanToken(t: String) = sp.edit().putString("clan_token", t).apply()

    /** A random code for this phone's reports, so the server counts one phone only once. Not tied to the user. */
    fun reportToken(): String = sp.getString("report_token", "") ?: ""
    fun setReportToken(t: String) = sp.edit().putString("report_token", t).apply()

    /** The state of this phone's own application (대기/예약/노출/거절 + reason), last good answer. */
    fun clanMineStatus(): String = sp.getString("clan_mine", "") ?: ""
    fun setClanMineStatus(json: String) = sp.edit().putString("clan_mine", json).apply()

    /** Anonymous impression/click counts waiting to be sent: {"clanId": {"i": n, "c": n}}; see [Clans.stat]. */
    fun clanStats(): String = sp.getString("clan_stats", "") ?: ""
    fun setClanStats(json: String) = sp.edit().putString("clan_stats", json).apply()
    fun clanStatsAt(): Long = sp.getLong("clan_stats_at", 0)
    fun setClanStatsAt(t: Long) = sp.edit().putLong("clan_stats_at", t).apply()

    /** Clans the user follows; their events show in the schedule tab. */
    fun clanFollowing(): Set<String> = sp.getStringSet("clan_following", emptySet()) ?: emptySet()
    fun setClanFollowing(ids: Set<String>) = sp.edit().putStringSet("clan_following", ids).apply()

    /** "Close" on the clan card hides it for the rest of the day. */
    fun clanCardClosedToday() = sp.getLong("clan_closed_day", -1) == java.time.LocalDate.now().toEpochDay()
    fun closeClanCard() = sp.edit().putLong("clan_closed_day", java.time.LocalDate.now().toEpochDay()).apply()

    /** A single start time the user chose to skip; alarms resume with the start after it. */
    fun skip(e: GameEvent) = sp.getLong("skip_${e.key}", 0L)
    fun setSkip(e: GameEvent, start: Long) = sp.edit().putLong("skip_${e.key}", start).apply()

    /** Name and zone of each world boss spawning at [start] (two on a double spawn), if a sync supplied them. */
    fun bossesAt(start: Long): List<Pair<String, String>> {
        val list = runCatching { org.json.JSONArray(bossList()) }.getOrNull() ?: return emptyList()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            .filter { Math.abs(it.optLong("t") - start) < 5 * MIN && it.optString("name").isNotBlank() }
            .map { it.optString("name") to it.optString("zone") }
            .distinctBy { it.first.lowercase() }
    }

    /** Boss names (lowercase) whose spawns the user doesn't want alarms for. */
    fun mutedBosses(): Set<String> = sp.getStringSet("muted_bosses", emptySet()) ?: emptySet()
    fun setMutedBosses(s: Set<String>) = sp.edit().putStringSet("muted_bosses", s).apply()
    /** false only when the boss names for this spawn are known and every one is muted. */
    fun bossWanted(start: Long): Boolean {
        val muted = mutedBosses()
        if (muted.isEmpty()) return true
        val names = bossesAt(start).map { it.first.lowercase().removePrefix("the ") }
        return names.isEmpty() || names.any { it !in muted }
    }

    companion object {
        /** Next 06:00 local time, when "mute today" ends. */
        fun nextSixAm(): Long {
            val c = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 6); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
            if (c.timeInMillis <= System.currentTimeMillis()) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
            return c.timeInMillis
        }

        const val SILENT = "silent"
        const val MAX_LEADS = 3
    }
}
