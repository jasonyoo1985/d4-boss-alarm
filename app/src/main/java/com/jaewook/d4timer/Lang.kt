package com.jaewook.d4timer

import android.app.Application
import android.content.Context
import java.util.Locale

/** App language: "auto" (phone language: Korean phones Korean, every other phone English), "ko" or "en". */
object Lang {
    @Volatile var en = false

    fun resolve(context: Context): Boolean = when (Prefs(context).lang()) {
        "ko" -> false
        "en" -> true
        else -> Locale.getDefault().language != "ko"
    }

    /** "ja" or "zh" (Traditional) when the phone uses it and the language is Auto: the page and notifications keep English text but show key names in that language. */
    @Volatile var sub = ""

    fun init(context: Context) {
        en = resolve(context)
        val l = Locale.getDefault()
        sub = if (!en || Prefs(context).lang() != "auto") "" else when {
            l.language == "ja" -> "ja"
            l.language == "zh" && (l.country in setOf("TW", "HK", "MO") || l.script == "Hant") -> "zh"
            else -> ""
        }
    }

    /** The language the page uses: "ko" or "en". */
    fun code(context: Context) = if (resolve(context)) "en" else "ko"

    fun t(ko: String, en: String) = if (Lang.en) en else ko

    fun locale(): Locale = if (en) Locale.US else Locale.KOREA
    fun hmPattern() = if (en) "h:mm a" else "HH:mm"
}

class App : Application() {
    override fun onCreate() { super.onCreate(); Lang.init(this) }
}
