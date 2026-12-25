package com.sine.player.backup

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves every setting, server, profile, button map, per-file choice, resume point and library
 * folder to one JSON file, and restores it on this or another TV. The file holds server passwords
 * and tokens, so keep it somewhere private.
 */
object Backup {
    private const val SUFFIX = ".sine-backup.json"

    /** Preference files that belong in a backup (caches and device-specific state are left out). */
    private fun prefsNames(context: Context): List<String> {
        val dir = File(context.applicationInfo.dataDir, "shared_prefs")
        val all = dir.listFiles()?.map { it.nameWithoutExtension }.orEmpty()
        val fixed = listOf("settings", "smb_servers", "remote_servers", "profiles", "key_map", "file_memory", "intro_memory", "auto_downloads", "live_tv", "my_list", "profile_settings")
        return fixed + all.filter { it == "resume" || it.startsWith("resume_") }
    }

    /** Where backups go and are looked for: Sine/backups on internal storage and each USB drive. */
    fun folders(context: Context): List<File> {
        val public = File(Environment.getExternalStorageDirectory(), "Sine/backups")
        val appDirs = context.getExternalFilesDirs("backups").filterNotNull()
        return (listOf(public) + appDirs).distinct()
    }

    fun list(context: Context): List<File> =
        folders(context).flatMap { it.listFiles()?.toList().orEmpty() }.filter { it.name.endsWith(SUFFIX) }.sortedByDescending { it.lastModified() }

    fun export(context: Context, toUsb: Boolean): File {
        val root = JSONObject().put("version", 1).put("created", System.currentTimeMillis())
        val prefs = JSONObject()
        prefsNames(context).forEach { name ->
            val values = JSONObject()
            context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                val entry = when (value) {
                    is Boolean -> JSONObject().put("t", "b").put("v", value)
                    is Int -> JSONObject().put("t", "i").put("v", value)
                    is Long -> JSONObject().put("t", "l").put("v", value)
                    is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                    is String -> JSONObject().put("t", "s").put("v", value)
                    is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(value.map { it.toString() }))
                    else -> null
                }
                entry?.let { values.put(key, it) }
            }
            prefs.put(name, values)
        }
        root.put("prefs", prefs)
        // Library folders only; the scan is redone after restoring.
        runCatching { JSONObject(File(context.filesDir, "library.json").readText()).optJSONArray("roots") }.getOrNull()?.let { root.put("libraryRoots", it) }

        val name = "Sine-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + SUFFIX
        val candidates = folders(context).let { if (toUsb) it.drop(1).drop(1) + it else it }
        for (dir in candidates) {
            val ok = runCatching {
                dir.mkdirs()
                File(dir, name).apply { writeText(root.toString(2)) }
            }.getOrNull()
            if (ok != null && ok.exists()) return ok
        }
        error("Couldn't write the backup anywhere")
    }

    /** Replaces this TV's preferences with the backup's, then restarts Sine. */
    fun restore(context: Context, file: File) {
        val root = JSONObject(file.readText())
        // Read all of it before changing anything, so a damaged file leaves this TV as it was.
        parse(root).forEach { (name, values) ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit(commit = true) {
                clear()
                values.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is String -> putString(key, value)
                        is Set<*> -> putStringSet(key, value.map { it.toString() }.toSet())
                    }
                }
            }
        }
        root.optJSONArray("libraryRoots")?.let { roots ->
            File(context.filesDir, "library.json").writeText(JSONObject().put("roots", roots).toString())
        }
        restart(context)
    }

    /** The backup's preference files with their typed values; throws when any of it is unreadable. */
    fun parse(root: JSONObject): Map<String, Map<String, Any>> {
        val prefs = root.getJSONObject("prefs")
        return prefs.keys().asSequence().associateWith { name ->
            require(name.matches(Regex("[A-Za-z0-9_-]+"))) { "Not a Sine backup" }
            val values = prefs.getJSONObject(name)
            values.keys().asSequence().mapNotNull { key ->
                val entry = values.getJSONObject(key)
                val value: Any? = when (entry.getString("t")) {
                    "b" -> entry.getBoolean("v")
                    "i" -> entry.getInt("v")
                    "l" -> entry.getLong("v")
                    "f" -> entry.getDouble("v").toFloat()
                    "s" -> entry.getString("v")
                    "ss" -> entry.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    else -> null
                }
                value?.let { key to it }
            }.toMap()
        }
    }

    private fun restart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)
        launch?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)?.let(context::startActivity)
        Runtime.getRuntime().exit(0)
    }
}
