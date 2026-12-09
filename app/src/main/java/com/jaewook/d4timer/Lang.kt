package com.jaewook.d4timer

import android.app.Application
import android.content.Context
import java.util.Locale

/** App language: "auto" (phone language: Korean phones Korean, every other phone English), "ko" or "en". */
object Lang {
    @Volatile var en = false

    fun resolve(context: Context): Boolean = when (Prefs(context).lang()) {
        "ko" -> false
        "en", "ja", "zh" -> true
        else -> Locale.getDefault().language != "ko"
    }

    /** "ja" or "zh" (Traditional) when the phone uses it and the language is Auto: the page and notifications keep English text but show key names in that language. */
    @Volatile var sub = ""

    fun init(context: Context) {
        en = resolve(context)
        val l = Locale.getDefault()
        sub = if (!en) "" else if (Prefs(context).lang() == "ja") "ja" else if (Prefs(context).lang() == "zh") "zh" else if (Prefs(context).lang() != "auto") "" else when {
            l.language == "ja" -> "ja"
            l.language == "zh" && (l.country in setOf("TW", "HK", "MO") || l.script == "Hant") -> "zh"
            else -> ""
        }
    }

    /** The language the page uses: "ko" or "en". */
    fun code(context: Context) = if (resolve(context)) "en" else "ko"

    fun t(ko: String, en: String) = if (!Lang.en) ko else if (sub == "") en else subText(en)

    private val EXACT = mapOf(
        " Notifications: " to listOf(" 通知: ", " 通知: "), " Exact alarms: " to listOf(" 正確なアラーム: ", " 精準鬧鐘: "),
        " Lock-screen alarm screen: " to listOf(" ロック画面アラーム: ", " 鎖定畫面鬧鐘: "), " Battery optimization: " to listOf(" 電池の最適化: ", " 電池最佳化: "),
        " Alarm volume: " to listOf(" アラーム音量: ", " 鬧鐘音量: "), " Phone Do Not Disturb: " to listOf(" おやすみモード: ", " 手機勿擾: "), "App " to listOf("アプリ ", "App "),
        "Alarm off notices" to listOf("アラームOFFのお知らせ", "鬧鐘關閉通知"), "Cancel" to listOf("キャンセル", "取消"), "Check today's checklist" to listOf("今日のチェックリストを確認", "查看今日清單"),
        "Checklist reminder" to listOf("チェックリスト通知", "清單提醒"), "D4 Boss Alarm PC app" to listOf("D4ボスアラーム PCアプリ", "D4 首領鬧鐘 PC 程式"), "D4 Boss Alarm on PC" to listOf("D4ボスアラーム PC版", "D4 首領鬧鐘 PC 版"),
        "D4 Boss Alarm settings backup" to listOf("D4ボスアラーム 設定バックアップ", "D4 首領鬧鐘 設定備份"), "D4 Boss Timer" to listOf("D4 ボスタイマー", "D4 首領計時器"),
        "It stays silent until you turn it back on. Your alert settings are kept." to listOf("ONに戻すまで鳴りません。設定は保持されます。", "重新開啟前不會響鈴，設定會保留。"),
        "Mute today" to listOf("今日はOFF", "今天先關閉"), "Next World Boss " to listOf("次のワールドボス ", "下一個世界首領 "), "Next World Boss" to listOf("次のワールドボス", "下一個世界首領"),
        "OK" to listOf("OK", "確定"), "Open app" to listOf("アプリを開く", "開啟 App"), "Season ends tomorrow" to listOf("シーズンは明日終了", "賽季明天結束"), "Season-end reminder" to listOf("シーズン終了通知", "賽季結束提醒"),
        "Send link to PC" to listOf("PCにリンク送信", "傳連結到 PC"), "Send settings backup" to listOf("設定バックアップを送信", "傳送設定備份"), "Send to PC" to listOf("PCに送信", "傳到 PC"), "Share" to listOf("共有", "分享"),
        "Skip this one" to listOf("今回だけ", "僅此次"), "Stop" to listOf("止める", "停止"), "Tap [Turn on] if you want it back" to listOf("戻すには[ONにする]をタップ", "想恢復請點[開啟]"), "Tap [Turn on] to ring again" to listOf("再び鳴らすには[ONにする]をタップ", "要再次響鈴請點[開啟]"),
        "The daily checklist resets at 6 AM" to listOf("毎日のチェックリストは朝6時にリセット", "每日清單於早上 6 點重置"), "Turn off" to listOf("解除", "關閉"), "Turn on" to listOf("ONにする", "開啟"), "Unmute" to listOf("ONに戻す", "取消靜音"),
        "World Boss " to listOf("ワールドボス ", "世界首領 "), "World Boss live " to listOf("ワールドボス進行中 ", "世界首領進行中 "), "World Boss live" to listOf("ワールドボス進行中", "世界首領進行中"), "alerts off" to listOf("通知OFF", "提醒關閉"), "on" to listOf("ON", "開"), "off" to listOf("OFF", "關"),
        "off (turn on in the Info tab)" to listOf("OFF (情報タブでON)", "關 (請在資訊分頁開啟)"), "off (may ring a few minutes late)" to listOf("OFF (数分遅れる場合あり)", "關 (可能晚幾分鐘響)"),
        "off (allow it in settings)" to listOf("OFF (設定で許可)", "關 (請在設定允許)"), "unrestricted" to listOf("制限なし", "不受限"),
        "on (if alerts are late, set the app to Unrestricted)" to listOf("適用中 (遅い時は「制限なし」に)", "已啟用 (若延遲請設為「不受限」)"),
        " (alarms use their own volume or are off)" to listOf(" (個別音量を使用中かOFF)", " (使用個別音量或已關閉)"), "Last alarm rang: " to listOf("最後に鳴ったアラーム: ", "最近響過的鬧鐘: "), "none yet" to listOf("まだありません", "尚無"), "next start " to listOf("次の開始 ", "下次開始 "),
    )
    private val RULES = listOf(
        Triple(Regex("^(.+) alerts$"), "\$1の通知", "\$1 提醒"), Triple(Regex("^(.+) alarm sound$"), "\$1のアラーム音", "\$1 鬧鐘鈴聲"),
        Triple(Regex("^Alerts before (.+) starts$"), "\$1の開始前にお知らせ", "\$1 開始前提醒"), Triple(Regex("^(.+) starts now!$"), "\$1が始まります！", "\$1 開始了！"),
        Triple(Regex("^(.+) in (\\d+) min$"), "\$1 あと\$2分", "\$1 還有 \$2 分鐘"), Triple(Regex("^(.+) alarm is off$"), "\$1のアラームはOFF", "\$1 鬧鐘已關閉"),
        Triple(Regex("^(.+) alarm has been off for (\\d+) days$"), "\$1のアラームが\$2日間OFF", "\$1 鬧鐘已關閉 \$2 天"), Triple(Regex("^Turn off the (.+) alarm\\?$"), "\$1のアラームを解除しますか？", "要關閉 \$1 鬧鐘嗎？"),
        Triple(Regex("^Season ends in (\\d+) days$"), "シーズン終了まで\$1日", "賽季剩 \$1 天"), Triple(Regex("^Starts (.+)$"), "開始 \$1", "開始 \$1"),
        Triple(Regex("^Skip this one: mute the rest of this round\n$"), "今回だけ: この回の残りをミュート\n", "僅此次: 靜音本輪剩餘提醒\n"),
    )

    private fun subText(en: String): String {
        val ix = if (sub == "ja") 0 else 1
        EXACT[en]?.let { return it[ix] }
        for ((re, ja, zh) in RULES) if (re.matches(en)) return re.replace(en, if (ix == 0) ja else zh)
        return en
    }

    fun locale(): Locale = if (en) Locale.US else Locale.KOREA
    fun hmPattern() = if (en) "h:mm a" else "HH:mm"
}

class App : Application() {
    override fun onCreate() { super.onCreate(); Lang.init(this) }
}
