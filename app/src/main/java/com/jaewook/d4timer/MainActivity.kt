package com.jaewook.d4timer

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.window.OnBackInvokedDispatcher
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import org.json.JSONArray
import org.json.JSONObject

/** The screen is a local web page (assets/index.html); this class bridges it to alarms and settings. */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private var insetTop = 0
    private var insetBottom = 0
    private var pageReady = false
    private var pendingUpdate: String? = null
    private var updateManager: com.google.android.play.core.appupdate.AppUpdateManager? = null
    private var updateInfo: com.google.android.play.core.appupdate.AppUpdateInfo? = null
    private var fromAlarm = false
    @Volatile private var lastOfferCode = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fromAlarm = intent?.getBooleanExtra(EXTRA_FROM_ALARM, false) == true
        // Each fresh open hands the slot to the next clan, so the approved clans share the exposure
        Clans.nextTurn(this)
        Schedule.events.forEach { Alarms.ensureChannel(this, it) }
        // Android 13+ with predictive back never calls onBackPressed, so route back through the page here too
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }

        // Draw behind the status and navigation bars (edge to edge); the page pads itself with the insets.
        // No bar colours are set in code: Android 15+ draws them transparent, older versions use the theme colour.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)

        web = WebView(this).apply {
            setBackgroundColor(Color.rgb(7, 5, 5))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addJavascriptInterface(Bridge(), "Android")
            // WebView shows no confirm()/prompt() boxes unless the app draws them; without this, buttons that ask
            // "are you sure?" or for a reason (take down, report, restore backup) did nothing at all
            webChromeClient = object : WebChromeClient() {
                override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    if (isFinishing) { result.cancel(); return true }
                    android.app.AlertDialog.Builder(this@MainActivity).setMessage(message)
                        .setPositiveButton(Lang.t("확인", "OK")) { _, _ -> result.confirm() }
                        .setNegativeButton(Lang.t("취소", "Cancel")) { _, _ -> result.cancel() }
                        .setOnCancelListener { result.cancel() }.show()
                    return true
                }

                override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    if (isFinishing) { result.cancel(); return true }
                    android.app.AlertDialog.Builder(this@MainActivity).setMessage(message)
                        .setPositiveButton(Lang.t("확인", "OK")) { _, _ -> result.confirm() }
                        .setOnCancelListener { result.cancel() }.show()
                    return true
                }

                override fun onJsPrompt(view: WebView, url: String, message: String, default: String?, result: JsPromptResult): Boolean {
                    if (isFinishing) { result.cancel(); return true }
                    val input = android.widget.EditText(this@MainActivity).apply { setText(default ?: "") }
                    android.app.AlertDialog.Builder(this@MainActivity).setMessage(message).setView(input)
                        .setPositiveButton(Lang.t("확인", "OK")) { _, _ -> result.confirm(input.text.toString()) }
                        .setNegativeButton(Lang.t("취소", "Cancel")) { _, _ -> result.cancel() }
                        .setOnCancelListener { result.cancel() }.show()
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    pageReady = true
                    pushInsets()
                    showPendingUpdate()
                }
            }
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(web) { _, insets ->
            val density = resources.displayMetrics.density
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
            )
            insetTop = (bars.top / density).toInt()
            insetBottom = (bars.bottom / density).toInt()
            pushInsets()
            insets
        }
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 5, 5))
            addView(web, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
        web.loadUrl("file:///android_asset/index.html")

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
        Alarms.scheduleAll(this)
        checkForUpdate()
        // Delayed so it never lands on top of the first screen or a permission prompt
        web.postDelayed({ if (!isFinishing) maybeAskReview() }, 20_000)
    }

    /** Reports download progress / completion of a flexible update to the page. */
    private val installListener = InstallStateUpdatedListener { st ->
        when (st.installStatus()) {
            InstallStatus.PENDING, InstallStatus.DOWNLOADING -> {
                val total = st.totalBytesToDownload()
                val pct = if (total > 0) (st.bytesDownloaded() * 100 / total).toInt() else 0
                js("window.updProgress && updProgress($pct)")
            }
            InstallStatus.DOWNLOADED -> js("window.updReady && updReady()")
            InstallStatus.FAILED, InstallStatus.CANCELED -> js("window.updFail && updFail()")
            else -> {}
        }
    }

    private fun js(code: String) = runOnUiThread { if (pageReady) web.evaluateJavascript(code, null) }

    /**
     * Looks for a newer Play Store version (flexible update). Nothing is downloaded until the user taps [업데이트].
     * The page's update sheet shows it; "later" hides it for the rest of the day (auto check only).
     * Play only gives the new version code, so its name and change notes come from season.json "release"
     * when that matches; otherwise the sheet shows without them. Always silent on failure outside Play installs;
     * a manual check ([업데이트 확인]) reports the result to the page instead.
     */
    private fun checkForUpdate(manual: Boolean = false) {
        val manager = updateManager ?: runCatching { AppUpdateManagerFactory.create(this) }.getOrNull() ?: run {
            if (manual) js("window.updResult && updResult('error')"); return
        }
        if (updateManager == null) {
            updateManager = manager
            runCatching { manager.registerListener(installListener) }
        }
        manager.appUpdateInfo.addOnSuccessListener { info ->
            if (isFinishing) return@addOnSuccessListener
            if (info.installStatus() == InstallStatus.DOWNLOADED) {
                js("window.updReady && updReady()"); return@addOnSuccessListener
            }
            if (info.installStatus() == InstallStatus.DOWNLOADING || info.installStatus() == InstallStatus.PENDING) {
                if (manual) js("window.updResult && updResult('busy')"); return@addOnSuccessListener
            }
            if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE ||
                !info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)
            ) {
                if (manual) js("window.updResult && updResult('latest')"); return@addOnSuccessListener
            }
            val code = info.availableVersionCode()
            if (!manual && Prefs(this).updateLaterToday(code)) return@addOnSuccessListener
            updateInfo = info
            val release = runCatching { JSONObject(Prefs(this).remoteConfig()).getJSONObject("release") }.getOrNull()
                ?.takeIf { it.optInt("code") == code }
            val offer = JSONObject().put("code", code)
                .put("current", packageManager.getPackageInfo(packageName, 0).versionName ?: "")
                .put("name", release?.optString("name") ?: "")
                .put("notes", release?.optJSONArray("notes") ?: JSONArray())
                .put("notesEn", release?.optJSONArray("notesEn") ?: JSONArray())
            pendingUpdate = "window.showUpdate && showUpdate($offer)"
            showPendingUpdate()
        }.addOnFailureListener { fallbackNotice(manual) }
    }

    /**
     * Installs Play can't check (sideloaded etc.): quietly compare season.json "release" with the running version
     * and, if newer, show the same sheet with a [Play 스토어] button. Silent when offline or nothing newer.
     */
    private fun fallbackNotice(manual: Boolean) {
        val release = runCatching { JSONObject(Prefs(this).remoteConfig()).getJSONObject("release") }.getOrNull()
        val code = release?.optInt("code") ?: 0
        val pi = packageManager.getPackageInfo(packageName, 0)
        val cur = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
        if (release == null || code <= cur) {
            if (manual) js("window.updResult && updResult('error')"); return
        }
        if (!manual && Prefs(this).updateLaterToday(code)) return
        updateInfo = null
        lastOfferCode = code
        val offer = JSONObject().put("code", code).put("store", true)
            .put("current", pi.versionName ?: "")
            .put("name", release.optString("name"))
            .put("notes", release.optJSONArray("notes") ?: JSONArray())
            .put("notesEn", release.optJSONArray("notesEn") ?: JSONArray())
        pendingUpdate = "window.showUpdate && showUpdate($offer)"
        showPendingUpdate()
    }

    private fun showPendingUpdate() {
        val js = pendingUpdate ?: return
        if (!pageReady) return
        pendingUpdate = null
        web.evaluateJavascript(js, null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FROM_ALARM, false)) {
            fromAlarm = true
            Clans.nextTurn(this)
        }
    }

    /** Asks for a Play rating once: after a week of use, 8+ opens, never from an alarm tap. Silent on any failure. */
    private fun maybeAskReview() {
        val p = Prefs(this)
        val opens = p.noteOpen()
        if (p.reviewAsked() || fromAlarm || opens < 8 || System.currentTimeMillis() - p.firstOpen() < 7 * 24 * 3600_000L) return
        runCatching {
            val mgr = com.google.android.play.core.review.ReviewManagerFactory.create(this)
            mgr.requestReviewFlow().addOnCompleteListener { t ->
                if (t.isSuccessful && !isFinishing) {
                    p.setReviewAsked()
                    runCatching { mgr.launchReviewFlow(this, t.result) }
                }
            }
        }
    }

    override fun onDestroy() {
        runCatching { updateManager?.unregisterListener(installListener) }
        super.onDestroy()
    }

    override fun onPause() {
        VolumePreview.stop(this)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        // Opening the app silences a ringing alarm
        AlarmSound.stop(this)
        Alarms.scheduleAll(this)
        refreshPage()
        if (System.currentTimeMillis() - Prefs(this).syncTime() > SYNC_EVERY) startSync()
        // A flexible update finished downloading while the app was in the background: offer the restart again
        updateManager?.appUpdateInfo?.addOnSuccessListener { if (it.installStatus() == InstallStatus.DOWNLOADED) js("window.updReady && updReady()") }
    }

    @Volatile private var syncing = false
    @Volatile private var lastReplyCheck = 0L

    private fun startSync() {
        if (syncing) return
        syncing = true
        refreshPage()
        Thread {
            Sync.run(applicationContext)
            syncing = false
            runOnUiThread { refreshPage() }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPage()
    }

    private fun pushInsets() {
        if (pageReady) web.evaluateJavascript("window.setInsets && setInsets($insetTop, $insetBottom)", null)
    }

    private fun refreshPage() {
        if (pageReady) web.evaluateJavascript("window.onState && onState()", null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = handleBack()

    /** Closes an open sheet or returns to the home tab; on the home tab the app goes to the background. */
    private fun handleBack() {
        web.evaluateJavascript("window.handleBack ? handleBack() : false") { handled ->
            if (handled != "true") moveTaskToBack(true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode < REQ_SOUND || resultCode != RESULT_OK || data == null) return
        val e = Schedule.events.getOrNull(requestCode - REQ_SOUND) ?: return
        @Suppress("DEPRECATION")
        val uri = data.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        val value = when {
            uri == null -> Prefs.SILENT
            uri == Settings.System.DEFAULT_ALARM_ALERT_URI -> null
            else -> uri.toString()
        }
        Alarms.changeSound(this, e, value)
        refreshPage()
    }

    /** Current phone alarm volume in percent. */
    private fun phoneAlarmVolume(): Int = try {
        val am = getSystemService(android.media.AudioManager::class.java)
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM)
        if (max > 0) am.getStreamVolume(android.media.AudioManager.STREAM_ALARM) * 100 / max else 100
    } catch (_: Exception) {
        100
    }

    /** An event whose alarm was turned down from a pop-up to a plain notification in the phone's settings. */
    private fun popupOffKey(): String? {
        val nm = getSystemService(NotificationManager::class.java)
        val prefs = Prefs(this)
        return Schedule.events.firstOrNull { e ->
            if (!prefs.isOn(e)) return@firstOrNull false
            Alarms.ensureChannel(this, e)
            val imp = nm.getNotificationChannel(Alarms.channelId(this, e))?.importance ?: return@firstOrNull false
            imp != NotificationManager.IMPORTANCE_NONE && imp < NotificationManager.IMPORTANCE_HIGH
        }?.key
    }

    private fun stateJson(): String {
        val prefs = Prefs(this)
        val events = JSONArray()
        for (base in Schedule.events) {
            val e = prefs.effective(base)
            events.put(
                JSONObject()
                    .put("key", e.key).put("name", e.koName)
                    .put("anchor", e.anchor).put("period", e.period).put("duration", e.duration)
                    .put("on", prefs.isOn(e)).put("leads", JSONArray(prefs.leads(e)))
                    .put("sound", Alarms.soundName(this, e))
                    .put("custom", prefs.hasCustomAnchor(e))
                    .put("repeat", prefs.repeat(e))
                    .put("vol", prefs.alarmVolume(e))
                    .put("quiet", prefs.quietFor(e))
                    .put("synced", prefs.hasSyncAnchor(e))
                    .put("skip", prefs.skip(e)),
            )
        }
        val notif = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        val pkg = packageManager.getPackageInfo(packageName, 0)
        val version = pkg.versionName
        // "What's new" once after an update; never after a fresh install
        // The last version code the user has seen is stored locally; a fresh install records it silently
        val code = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode.toInt() else @Suppress("DEPRECATION") pkg.versionCode
        val seen = prefs.lastSeenCode()
        val whatsNew = if (seen > 0) code > seen
            else prefs.newsSeen() != version && pkg.firstInstallTime != pkg.lastUpdateTime
        if (seen == 0 && !whatsNew) prefs.setLastSeenCode(code)
        return JSONObject()
            .put("version", version).put("whatsNew", whatsNew).put("notif", notif).put("exact", Alarms.canExact(this))
            .put("events", events)
            .put("onlyOpen", prefs.onlyOpen())
            .put("popupOff", popupOffKey() ?: JSONObject.NULL).put("lockOff", !AlarmActivity.allowed(this))
            .put("seasonRemind", prefs.seasonRemind())
            .put("muted", prefs.mutedNow()).put("clRemind", prefs.clRemind()).put("clRemindMin", prefs.clRemindMin())
            .put("mutedBosses", JSONArray(prefs.mutedBosses().toList()))
            .put("followDnd", prefs.followDnd()).put("rampUp", prefs.rampUp()).put("lang", Lang.code(this)).put("sub", Lang.sub).put("langPref", prefs.lang()).put("dndNow", AlarmReceiver.phoneDnd(this))
            .put("phoneVol", phoneAlarmVolume())
            .put("season", prefs.remoteSeason() ?: JSONObject.NULL)
            .put("clan", Clans.featured(this) ?: JSONObject.NULL)
            .put("clans", Clans.cached(this) ?: JSONObject.NULL)
            .put("clanEvents", Clans.events(this))
            .put("clanFollowing", JSONArray(prefs.clanFollowing().toList()))
            .put("clanMine", prefs.clanToken().isNotEmpty())
            .put("clanMineStatus", Clans.mineStatus(this) ?: JSONObject.NULL)
            // A one-line notice the developer can post from season.json; the page checks its end date
            .put("notice", runCatching { JSONObject(prefs.remoteConfig()).getJSONObject("notice") }.getOrNull() ?: JSONObject.NULL)
            // The card only greets someone who came in from an alarm, and only once a day if closed
            .put("fromAlarm", fromAlarm && !prefs.clanCardClosedToday())
            .put("bossList", JSONArray(prefs.bossList()))
            .put("feedback", prefs.feedback())
            .put(
                "sync",
                JSONObject().put("ok", prefs.syncOk()).put("msg", prefs.syncMessage()).put("time", prefs.syncTime())
                    .put("running", syncing),
            )
            .put(
                "quiet",
                JSONObject().put("on", prefs.quietOn()).put("start", prefs.quietStart()).put("end", prefs.quietEnd()).put("days", prefs.quietDays()),
            )
            .toString()
    }

    /** Methods the page calls as window.Android.*; they run off the UI thread. */
    inner class Bridge {
        private fun event(key: String) = Schedule.byKey(key)

        @JavascriptInterface
        fun getState(): String = stateJson()

        /** Saves the message and tries to send it now; if that fails it goes out on a later sync. */
        @JavascriptInterface
        fun sendFeedback(stars: Int, text: String) {
            val version = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
            Feedback.add(this@MainActivity, stars, text, version)
            runOnUiThread { refreshPage() }
            Thread {
                Feedback.sync(applicationContext)
                runOnUiThread { refreshPage() }
            }.start()
        }

        /** Shares the PC alarm page with this phone's alert settings in the link (lead minutes, 0 = off). */
        @JavascriptInterface
        fun sharePcLink() {
            val prefs = Prefs(this@MainActivity)
            val query = Schedule.events.joinToString("&") { e ->
                val lead = if (prefs.isOn(e)) prefs.leads(e).minOrNull() ?: 0 else 0
                "${e.key}=$lead"
            }
            val link = "$PC_PAGE?$query"
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, Lang.t("디아4 월드보스 알람 PC", "D4 Boss Alarm on PC"))
                .putExtra(Intent.EXTRA_TEXT, Lang.t("PC에서 열면 알림이 울려요 (탭을 열어 두세요)", "Open this on your PC and it will ring (keep the tab open)") + "\n$link")
            runOnUiThread { startActivity(Intent.createChooser(send, Lang.t("PC로 링크 보내기", "Send link to PC"))) }
        }

        /** PC HUD promo: plain address to the phone's share sheet (no settings in the link). */
        @JavascriptInterface
        fun sharePcHud() {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, Lang.t("디아4 보스 알람 PC 프로그램", "D4 Boss Alarm PC app"))
                .putExtra(Intent.EXTRA_TEXT, Lang.t("게임 화면 위에 보스 타이머를 띄우는 PC 프로그램이에요 (Windows)", "A PC app that shows the boss timer over your game (Windows)") + "\n$PC_PAGE")
            runOnUiThread { startActivity(Intent.createChooser(send, Lang.t("PC로 링크 보내기", "Send link to PC"))) }
        }

        @JavascriptInterface
        fun copyPcHud() = runOnUiThread {
            try {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("D4 alarm", "d4alarm.stackupinfra.com"))
            } catch (e: Exception) {}
        }

        @JavascriptInterface
        fun startUpdate() = runOnUiThread {
            val manager = updateManager ?: return@runOnUiThread
            val info = updateInfo ?: return@runOnUiThread
            val ok = runCatching {
                manager.startUpdateFlowForResult(info, this@MainActivity, AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(), REQ_UPDATE)
            }.isSuccess
            if (!ok) js("window.updFail && updFail()")
        }

        @JavascriptInterface
        fun openStore() = runOnUiThread {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))) }
                .recoverCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName"))) }
        }

        /** [다시 시작]: installs the downloaded update and restarts the app. */
        @JavascriptInterface
        fun completeUpdate() = runOnUiThread { runCatching { updateManager?.completeUpdate() } }

        /** [업데이트 확인]: the result comes back through updResult('latest'|'error'|'busy') or the update sheet. */
        @JavascriptInterface
        fun checkUpdate() = runOnUiThread { checkForUpdate(manual = true) }

        @JavascriptInterface
        fun updateLater() {
            val c = updateInfo?.availableVersionCode() ?: lastOfferCode
            if (c > 0) Prefs(this@MainActivity).setUpdateLater(c)
        }

        @JavascriptInterface
        fun markNewsSeen() {
            val pi = packageManager.getPackageInfo(packageName, 0)
            Prefs(this@MainActivity).setNewsSeen(pi.versionName ?: "")
            Prefs(this@MainActivity).setLastSeenCode(if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode)
        }

        /** Opening the feedback tab looks for new replies (at most once a minute). */
        @JavascriptInterface
        fun checkReplies() {
            val now = System.currentTimeMillis()
            if (now - lastReplyCheck < MIN) return
            lastReplyCheck = now
            Thread {
                Feedback.sync(applicationContext)
                runOnUiThread { refreshPage() }
            }.start()
        }

        @JavascriptInterface
        fun markFeedbackSeen() {
            Feedback.markSeen(this@MainActivity)
            runOnUiThread { refreshPage() }
        }

        @JavascriptInterface
        fun setSeasonRemind(on: Boolean) {
            Prefs(this@MainActivity).setSeasonRemind(on)
            SeasonReminder.schedule(applicationContext)
        }

        /** Shares the settings text (e.g. to the user's own chat) so it can be restored on another phone. */
        @JavascriptInterface
        fun backupSettings() = runOnUiThread {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, Lang.t("디아4 보스알람 설정 백업", "D4 Boss Alarm settings backup"))
                .putExtra(Intent.EXTRA_TEXT, SettingsBackup.export(this@MainActivity))
            runCatching { startActivity(Intent.createChooser(send, Lang.t("설정 백업 보내기", "Send settings backup"))) }
        }

        /** Restores from the copied backup text on the clipboard; the page gets the count back (-1 = no backup found). */
        @JavascriptInterface
        fun restoreSettings() = runOnUiThread {
            val text = runCatching {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()
            }.getOrNull().orEmpty()
            val n = SettingsBackup.restore(this@MainActivity, text)
            if (n > 0) Alarms.scheduleAll(applicationContext)
            web.evaluateJavascript("window.restoreDone && restoreDone($n)", null)
        }

        @JavascriptInterface
        fun setOnlyOpen(on: Boolean) = Prefs(this@MainActivity).setOnlyOpen(on)

        /** Opens a clan's open chat or Discord invite; any other link is ignored (see [Clans.okLink]). */
        @JavascriptInterface
        fun openClanLink(url: String) = runOnUiThread {
            if (Clans.okLink(url)) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }

        /** Counts a clan card shown ("i") or a join/share tap ("c"); anonymous, see [Clans.stat]. */
        @JavascriptInterface
        fun clanStat(id: String, kind: String) {
            Thread { runCatching { Clans.stat(applicationContext, id, kind) } }.start()
        }

        /** Sends the clan's name and how to join to this phone's own chat, to open on the PC. */
        @JavascriptInterface
        fun shareClan(name: String, text: String) = runOnUiThread {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, name)
                .putExtra(Intent.EXTRA_TEXT, text)
            runCatching { startActivity(Intent.createChooser(send, Lang.t("PC로 보내기", "Send to PC"))) }
        }

        @JavascriptInterface
        fun followClan(id: String, on: Boolean) {
            val prefs = Prefs(this@MainActivity)
            prefs.setClanFollowing(if (on) prefs.clanFollowing() + id else prefs.clanFollowing() - id)
            runOnUiThread { refreshPage() }
        }

        @JavascriptInterface
        fun closeClanCard() {
            Prefs(this@MainActivity).closeClanCard()
            fromAlarm = false
            runOnUiThread { refreshPage() }
        }

        /** The page gets the server's answer back through window.clanDone(tag, text). */
        private fun answer(tag: String, text: String?) = runOnUiThread {
            refreshPage()
            val payload = JSONObject().put("tag", tag).put("text", text ?: "")
            web.evaluateJavascript("window.clanDone && clanDone($payload)", null)
        }

        @JavascriptInterface
        fun applyClan(json: String) {
            Thread {
                val form = runCatching { JSONObject(json) }.getOrNull() ?: JSONObject()
                answer("apply", Clans.apply(applicationContext, form))
            }.start()
        }

        @JavascriptInterface
        fun stopMyClan() {
            Thread { answer("stop", Clans.stopMine(applicationContext)) }.start()
        }

        @JavascriptInterface
        fun reportClan(id: String, reason: String) {
            Thread { answer("report", Clans.report(applicationContext, id, reason)) }.start()
        }

        @JavascriptInterface
        fun clanAdmin(pw: String, action: String, id: String, extra: String) {
            Thread { answer("admin", Clans.admin(applicationContext, pw, action, id, extra)) }.start()
        }

        @JavascriptInterface
        fun syncClans() {
            Thread {
                Clans.sync(applicationContext)
                runOnUiThread { refreshPage() }
            }.start()
        }

        @JavascriptInterface
        fun setFollowDnd(on: Boolean) = Prefs(this@MainActivity).setFollowDnd(on)

        /** "auto", "ko" or "en"; the page reloads itself afterwards. */
        /** The page tells which tab is open (the banner now shows on every tab, so nothing to do). */
        /** Shares a plain text line (e.g. the next boss time) through the phone's share sheet. */
        @JavascriptInterface
        fun shareText(text: String) = runOnUiThread {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            runCatching { startActivity(Intent.createChooser(send, Lang.t("공유하기", "Share"))) }
        }

        @JavascriptInterface
        fun setPage(p: String) {}

        /** Plain-language check of everything an alarm needs, one line each (already in the app language). */
        @JavascriptInterface
        fun diagnostics(): String {
            val c = this@MainActivity
            val nm = c.getSystemService(NotificationManager::class.java)
            val am = c.getSystemService(android.app.AlarmManager::class.java)
            val pm = c.getSystemService(android.os.PowerManager::class.java)
            val au = c.getSystemService(android.media.AudioManager::class.java)
            fun ok(b: Boolean) = if (b) "✓" else "✗"
            val lines = JSONArray()
            val notif = nm.areNotificationsEnabled()
            lines.put(ok(notif) + Lang.t(" 알림 권한: ", " Notifications: ") + Lang.t(if (notif) "켜짐" else "꺼짐 (정보 탭에서 켜기)", if (notif) "on" else "off (turn on in the Info tab)"))
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            lines.put(ok(exact) + Lang.t(" 정확한 시간 알람: ", " Exact alarms: ") + Lang.t(if (exact) "켜짐" else "꺼짐 (몇 분 늦게 울릴 수 있어요)", if (exact) "on" else "off (may ring a few minutes late)"))
            val full = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
            lines.put(ok(full) + Lang.t(" 잠금화면 알람 화면: ", " Lock-screen alarm screen: ") + Lang.t(if (full) "켜짐" else "꺼짐 (설정에서 허용 필요)", if (full) "on" else "off (allow it in settings)"))
            val bat = pm.isIgnoringBatteryOptimizations(packageName)
            lines.put((if (bat) "✓" else "•") + Lang.t(" 배터리 최적화: ", " Battery optimization: ") + Lang.t(if (bat) "제한 없음" else "적용 중 (알람이 늦으면 앱을 '제한 없음'으로)", if (bat) "unrestricted" else "on (if alerts are late, set the app to Unrestricted)"))
            val vol = au.getStreamVolume(android.media.AudioManager.STREAM_ALARM) * 100 / au.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM)
            val prefsD = Prefs(c)
            val needVol = Schedule.events.any { prefsD.isOn(it) && prefsD.alarmVolume(it) < 0 }
            lines.put((if (vol >= 30) "✓" else if (needVol) "✗" else "•") + Lang.t(" 알람 볼륨: ", " Alarm volume: ") + "$vol%" + if (vol < 30 && !needVol) Lang.t(" (알람별 음량을 쓰거나 알람이 꺼져 있어요)", " (alarms use their own volume or are off)") else "")
            val dnd = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            lines.put((if (dnd) "•" else "✓") + Lang.t(" 폰 방해금지: ", " Phone Do Not Disturb: ") + Lang.t(if (dnd) "켜짐" else "꺼짐", if (dnd) "on" else "off"))
            val now = System.currentTimeMillis()
            val lr = Prefs(c).lastRing()
            val lrText = if (lr == 0L) Lang.t("아직 없음", "none yet") else java.text.SimpleDateFormat(if (Lang.en) "M/d h:mm a" else "M월 d일 HH:mm", Lang.locale()).format(java.util.Date(lr)) + " · " + event(Prefs(c).lastRingKey().ifEmpty { "boss" }).name
            lines.put("• " + Lang.t("마지막으로 울린 알람: ", "Last alarm rang: ") + lrText)
            val df = java.text.SimpleDateFormat(Lang.hmPattern(), Lang.locale())
            for (e in Schedule.events) {
                val on = Prefs(c).isOn(e)
                lines.put("• " + e.name + ": " + if (on) Lang.t("다음 시작 ", "next start ") + df.format(java.util.Date(Schedule.nextStart(e, now))) else Lang.t("알림 꺼짐", "alerts off"))
            }
            lines.put("• " + Lang.t("앱 ", "App ") + (packageManager.getPackageInfo(packageName, 0).versionName ?: "") + " · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}")
            return lines.toString()
        }

        @JavascriptInterface
        fun setLang(v: String) { Prefs(this@MainActivity).setLang(v); Lang.init(this@MainActivity) }

        @JavascriptInterface
        fun setRampUp(on: Boolean) = Prefs(this@MainActivity).setRampUp(on)

        /** Rings the world boss alarm in 5 seconds through the real alarm path, so sound, volume and lock screen can be checked. */
        @JavascriptInterface
        fun testAlarm() {
            val app = applicationContext
            val at = System.currentTimeMillis() + 5_000L
            val i = Intent(app, AlarmReceiver::class.java)
                .putExtra(Alarms.EXTRA_KEY, "boss").putExtra(Alarms.EXTRA_START, at + 60_000L).putExtra(AlarmReceiver.EXTRA_TEST, true)
            val pi = android.app.PendingIntent.getBroadcast(app, 99, i, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val am = app.getSystemService(android.app.AlarmManager::class.java)
            runCatching { if (Alarms.canExact(app)) am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi) }
        }

        @JavascriptInterface
        fun openBatterySettings() = runOnUiThread {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }.onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            }
        }

        @JavascriptInterface
        fun openDndSettings() = runOnUiThread {
            runCatching { startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) }
        }

        /** Percent used while this event rings, or -1 to keep the phone's alarm volume. */
        @JavascriptInterface
        fun setAlarmVolume(key: String, v: Int) =
            Prefs(this@MainActivity).setAlarmVolume(event(key), if (v < 0) -1 else v.coerceIn(10, 100))

        /** Skip (or un-skip) the alarm for one start time. */
        @JavascriptInterface
        fun setSkip(key: String, start: String) {
            val e = event(key)
            Prefs(this@MainActivity).setSkip(e, start.toLongOrNull() ?: 0L)
            Alarms.schedule(this@MainActivity, e)
            runOnUiThread { refreshPage() }
        }

        @JavascriptInterface
        fun setOn(key: String, on: Boolean) {
            val e = event(key)
            Prefs(this@MainActivity).setOn(e, on)
            Alarms.schedule(this@MainActivity, e)
            if (on) OffReminder.clear(this@MainActivity, e) else OffReminder.schedule(this@MainActivity, e)
        }

        @JavascriptInterface
        fun setMutedBosses(csv: String) {
            Prefs(this@MainActivity).setMutedBosses(csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet())
            Alarms.scheduleAll(this@MainActivity)
        }

        @JavascriptInterface
        fun setLeads(key: String, mins: String) {
            val e = event(key)
            Prefs(this@MainActivity).setLeads(e, mins.split(",").mapNotNull { it.trim().toIntOrNull() }.ifEmpty { listOf(5) })
            Alarms.schedule(this@MainActivity, e)
        }

        @JavascriptInterface
        fun setAnchor(key: String, epochMs: String) {
            val e = event(key)
            Prefs(this@MainActivity).setAnchor(e, epochMs.toLong())
            Alarms.schedule(this@MainActivity, e)
        }

        @JavascriptInterface
        fun resetAnchor(key: String) {
            val e = event(key)
            Prefs(this@MainActivity).resetAnchor(e)
            Alarms.schedule(this@MainActivity, e)
        }

        @JavascriptInterface
        fun syncNow() = runOnUiThread { startSync() }

        @JavascriptInterface
        fun getSyncRaw(): String = Prefs(this@MainActivity).syncRaw()

        @JavascriptInterface
        fun setRepeat(key: String, on: Boolean) = Prefs(this@MainActivity).setRepeat(event(key), on)

        @JavascriptInterface
        fun setQuiet(on: Boolean, start: Int, end: Int) {
            Prefs(this@MainActivity).setQuiet(on, start, end)
            Alarms.scheduleAll(this@MainActivity)
        }

        @JavascriptInterface
        fun setQuietDays(mask: Int) {
            Prefs(this@MainActivity).setQuietDays(mask)
            Alarms.scheduleAll(this@MainActivity)
        }

        /** "Mute today": nothing rings until 06:00. Also used by the widget button. */
        @JavascriptInterface
        fun muteToday(on: Boolean) {
            Prefs(this@MainActivity).setMuteUntil(if (on) Prefs.nextSixAm() else 0L)
            Widgets.refreshAll(applicationContext)
        }

        @JavascriptInterface
        fun setChecklistRemind(on: Boolean, min: Int) {
            Prefs(this@MainActivity).setClRemind(on, min)
            ChecklistReminder.schedule(applicationContext)
        }

        @JavascriptInterface
        fun setQuietFor(key: String, on: Boolean) {
            val e = event(key)
            Prefs(this@MainActivity).setQuietFor(e, on)
            Alarms.schedule(this@MainActivity, e)
        }

        /** Plays this event's sound for a moment at the given volume (percent). */
        @JavascriptInterface
        fun previewVolume(key: String, v: Int) = runOnUiThread { VolumePreview.play(this@MainActivity, event(key), v) }

        @JavascriptInterface
        fun test(key: String) {
            val e = event(key)
            AlarmReceiver.notify(this@MainActivity, e, System.currentTimeMillis() + Prefs(this@MainActivity).leads(e).last() * MIN)
        }

        @JavascriptInterface
        fun pickSound(key: String) = runOnUiThread {
            val e = event(key)
            val current = Alarms.soundUri(this@MainActivity, e)
            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, Lang.t("${e.name} 알람음", "${e.name} alarm sound"))
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_ALARM_ALERT_URI)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, current)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_SOUND + Schedule.events.indexOf(e))
        }

        /** Opens a page in the phone's browser (helltides.com for checking times, the developer's site, op.gg builds). */
        @JavascriptInterface
        fun openUrl(url: String) = runOnUiThread {
            if (url.startsWith("https://helltides.com/") || url == "https://www.stackupinfra.com") {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            } else if (url.startsWith("https://op.gg/ko/diablo4/")) {
                // Custom Tab extras without the androidx library: the page opens over the app and back returns here
                val tab = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
                    .putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", 0xFF0F0B0A.toInt())
                runCatching { startActivity(tab) }
            }
        }

        @JavascriptInterface
        fun openNotifSettings() = runOnUiThread {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
            )
        }

        @JavascriptInterface
        fun openPopupSettings() = runOnUiThread {
            val key = popupOffKey()
            val i = when {
                key != null -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, Alarms.channelId(this@MainActivity, event(key)))
                Build.VERSION.SDK_INT >= 34 -> Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))
                else -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            runCatching { startActivity(i) }.onFailure { openNotifSettings() }
        }

        @JavascriptInterface
        fun openExactSettings() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }
    }

    companion object {
        /** Set on the notification's tap intent so the clan card only greets people coming from an alarm. */
        const val EXTRA_FROM_ALARM = "from_alarm"
        private const val REQ_NOTIF = 1
        private const val REQ_UPDATE = 2
        private const val REQ_SOUND = 100
        private const val SYNC_EVERY = 10 * MIN
        private const val PC_PAGE = "https://d4alarm.stackupinfra.com/"
    }
}
