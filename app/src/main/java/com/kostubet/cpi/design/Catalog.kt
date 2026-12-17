package com.kostubet.cpi.design

import android.app.Activity
import android.app.ActivityManager
import android.os.Build
import android.os.StatFs
import android.text.format.Formatter
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.ui.UiLanguage
import org.json.JSONArray
import org.json.JSONObject

internal data class Choice(val label: String, val to: String?)

internal data class Setting(
    val id: String,
    val kind: String,
    val title: String,
    val summary: String? = null,
    val valueLabel: String? = null,
    val icon: String? = null,
    val to: String? = null,
    val checked: Boolean = false,
    val value: Float = 50f,
    val selected: Int = 0,
    val choices: List<Choice> = emptyList(),
)

internal data class Group(val title: String, val rows: List<Setting>)

internal data class Page(
    val id: String,
    val title: String,
    val groups: List<Group>,
    val tabs: List<Choice>,
    val selectedTab: Int,
)

private val SEARCH_WHITESPACE = Regex("\\s+")

internal class Catalog(activity: Activity) {
    private val isEn = UiLanguage.tag(activity) == "en"
    private val source = activity.assets.open(if (isEn) "preview_en.json" else "preview.json").bufferedReader().use { it.readText() }

    private val sourcePages: Map<String, Page> = JSONArray(source).objects().map { page ->
        Page(
            id = page.getString("id"),
            title = page.getString("title"),
            groups = page.getJSONArray("sections").objects().map { group ->
                Group(group.optString("caption"), group.getJSONArray("items").objects().map { item ->
                    val id = item.getString("id")
                    val end = when (id) {
                        "about-Версия модуля" -> BuildConfig.VERSION_NAME
                        "about-Сборка модуля" -> BuildConfig.VERSION_CODE.toString()
                        else -> item.string("end")
                    }
                    Setting(
                        id = id,
                        kind = item.getString("kind"),
                        title = item.getString("label"),
                        summary = item.string("supporting")?.let { deviceValue(activity, it) },
                        valueLabel = end,
                        icon = item.string("icon"),
                        to = item.string("to"),
                        checked = item.optBoolean("checked"),
                        value = item.optDouble("value", 50.0).toFloat().coerceIn(0f, 100f),
                        selected = item.optInt("selected"),
                        choices = item.choices(),
                    )
                }.filter { it.to != "restarts" })
            }.filter { it.rows.isNotEmpty() },
            tabs = page.choices(),
            selectedTab = page.optInt("selectedTab"),
        )
    }.associateBy(Page::id)

    private val scopedPages = ProfileScope.sections.keys.associate { id ->
        val route = "presets/$id"
        val title = sourcePages.getValue(id).title
        route to sourcePages.getValue("presets").copy(id = route, title = title + if (isEn) " · Presets" else " · Профили")
    }

    private fun withProfiles(page: Page): Page {
        val root = if (page.id == "notifications") "shade" else page.id
        if (root !in ProfileScope.sections) return page
        val route = "presets/$root"
        val groups = page.groups.map { group ->
            group.copy(rows = group.rows.map { if (it.to == "presets") it.copy(to = route) else it })
        }
        if (groups.any { group -> group.rows.any { it.to == route } }) return page.copy(groups = groups)
        val link = Setting("profiles-${page.id}", "arrowRow", if (isEn) "Saved settings" else "Сохранённые настройки", to = route)
        return page.copy(groups = groups + Group("", listOf(link)))
    }

    val featureGroups: List<Group> = sourcePages.getValue("features").groups
    val byId: Map<String, Page> = sourcePages.mapValues { withProfiles(it.value) } + scopedPages + featureGroups.associate { group ->
        val id = featureGroupRoute(group)
        id to Page(id, group.title, listOf(group.copy(title = "")), emptyList(), 0)
    }

    private val refreshedGroups: Map<String, List<Group>> by lazy { byId.mapValues { (_, page) -> page.refreshedGroups(isEn) } }

    operator fun get(id: String): Page = checkNotNull(byId[id]) { "Missing preview page: $id" }

    fun groups(id: String, layout: PreviewLayout): List<Group> =
        if (layout == PreviewLayout.Refreshed) refreshedGroups.getValue(id) else get(id).groups

    fun search(query: String, layout: PreviewLayout): List<Group> {
        val tokens = query.lowercase().replace('ё', 'е').trim().split(SEARCH_WHITESPACE).filter(String::isNotBlank)
        val sections = groups("features", layout)
        if (tokens.isEmpty()) return sections
        fun match(text: String) = text.lowercase().replace('ё', 'е').let { label -> tokens.all(label::contains) }
        val destinations = sections.flatMap(Group::rows).mapNotNull(Setting::to)
        val results = byId.values.filter { page ->
            page.id in destinations || page.tabs.any { it.to in destinations } ||
                page.id in listOf("flex-grid", "settings")
        }.flatMap { page ->
            groups(page.id, layout).flatMap(Group::rows).filter { row ->
                match("${page.title} ${row.title} ${row.summary.orEmpty()}")
            }.map { row ->
                Setting("search-${row.id}", "arrowRow", row.title, page.title, to = page.id)
            }
        }.distinctBy { it.title to it.to }
        return sections.mapNotNull { group ->
            group.rows.filter { match(it.title) }.takeIf(List<Setting>::isNotEmpty)?.let { Group(group.title, it) }
        } + listOfNotNull(results.take(60).takeIf(List<Setting>::isNotEmpty)?.let { Group(if (isEn) "Parameters" else "Параметры", it) })
    }

    private fun JSONObject.choices() = optJSONArray("tabs")?.objects()
        ?.map { Choice(it.getString("label"), it.string("to")) }.orEmpty()

    private fun JSONArray.objects() = List(length(), ::getJSONObject)
    private fun JSONObject.string(key: String) = optString(key).takeIf(String::isNotBlank)

    private fun deviceValue(activity: Activity, key: String): String {
        if (key == "@ui_module_version_build") {
            return "${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}"
        }
        if (!key.startsWith("@ui_device_")) return key
        return runCatching {
            when (key.removePrefix("@ui_device_")) {
                "model" -> Build.MODEL
                "region" -> activity.resources.configuration.locales[0].displayCountry
                "android" -> "${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}"
                "firmware" -> Build.DISPLAY
                "abi" -> Build.SUPPORTED_ABIS.joinToString()
                "fingerprint" -> Build.FINGERPRINT
                "kernel" -> System.getProperty("os.version").orEmpty()
                "soc" -> "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim()
                "board" -> Build.BOARD
                "patch" -> Build.VERSION.SECURITY_PATCH
                "memory" -> {
                    val info = ActivityManager.MemoryInfo()
                    activity.getSystemService(ActivityManager::class.java)?.let { manager ->
                        manager.getMemoryInfo(info)
                        Formatter.formatFileSize(activity, info.totalMem)
                    }.orEmpty()
                }
                "storage" -> Formatter.formatFileSize(activity, StatFs(activity.filesDir.absolutePath).totalBytes)
                "display" -> activity.display?.mode?.let {
                    "${it.physicalWidth} × ${it.physicalHeight} · ${it.refreshRate.toInt()} Гц"
                }.orEmpty()
                else -> ""
            }.ifBlank { "Нет данных" }
        }.getOrDefault("Нет данных")
    }
}
