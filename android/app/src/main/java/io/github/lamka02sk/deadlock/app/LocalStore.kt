package io.github.lamka02sk.deadlock.app

import android.content.SharedPreferences
import io.github.lamka02sk.deadlock.remote.Project
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Phone-only state as JSON in SharedPreferences: settings, the current project, open tabs per project. */
class LocalStore(private val prefs: SharedPreferences) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun <T> read(key: String, ser: KSerializer<T>): T? =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString(ser, it) }.getOrNull() } // damaged → default

    private fun <T> write(key: String, ser: KSerializer<T>, value: T?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, json.encodeToString(ser, value)) }.apply()
    }

    var settings: PhoneSettings
        get() = read(SETTINGS, PhoneSettings.serializer()) ?: PhoneSettings()
        set(v) = write(SETTINGS, PhoneSettings.serializer(), v)

    var project: Project?
        get() = read(PROJECT, Project.serializer())
        set(v) = write(PROJECT, Project.serializer(), v)

    fun tabs(project: String): TabList = prefs.getString(TABS + project, null)?.let { tabList(json, it) } ?: TabList()

    fun saveTabs(project: String, tabs: TabList) = write(TABS + project, TabList.serializer(), tabs)

    private companion object {
        const val SETTINGS = "settings"
        const val PROJECT = "project"
        const val TABS = "tabs:"
    }
}

/**
 * A stored tab list, one tab at a time: a tab of an older or newer shape (a kind this version does not know,
 * an object tab without its object) is dropped and the others stay. Damaged JSON gives an empty list.
 */
fun tabList(json: Json, text: String): TabList {
    val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return TabList()
    val tabs = (o["tabs"] as? JsonArray).orEmpty().mapNotNull { e ->
        runCatching { json.decodeFromJsonElement(OpenTab.serializer(), e) }.getOrNull()?.takeIf { it.restorable }
    }
    val current = (o["current"] as? JsonPrimitive)?.contentOrNull?.takeIf { c -> tabs.any { it.id == c } }
    return TabList(tabs, current)
}

/** A tab that can open again: an object tab needs its object, a file tab its path. */
private val OpenTab.restorable get() = when (kind) {
    TabKind.Object -> ref != null
    TabKind.File -> path.isNotEmpty()
    else -> true
}
