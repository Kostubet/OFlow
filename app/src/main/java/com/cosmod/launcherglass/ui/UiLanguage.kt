package com.cosmod.launcherglass.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

object UiLanguage {
    private const val KEY="ui_language"
    @Volatile private var cachedTag: String? = null
    fun tag(context: Context): String {
        cachedTag?.let { return it }
        val resolved = context.getSharedPreferences(SettingsProvider.PREFS_NAME,Context.MODE_PRIVATE)
            .getString(KEY,null)?.takeIf { it=="ru" || it=="en" }
            ?: if(Resources.getSystem().configuration.locales[0].language=="ru")"ru" else "en"
        cachedTag = resolved
        return resolved
    }
    fun wrap(context: Context): Context = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
        setLocale(Locale.forLanguageTag(tag(context)))
    })
    fun choose(context:Context,tag:String) {
        cachedTag = tag.takeIf { it=="ru" || it=="en" }
        context.getSharedPreferences(SettingsProvider.PREFS_NAME,Context.MODE_PRIVATE).edit().putString(KEY,tag).apply()
    }
}
