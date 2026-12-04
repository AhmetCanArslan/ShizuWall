package com.arslan.shizuwall.trackers

import android.content.Context
import org.json.JSONObject

object UadRegistry {

    data class Entry(val level: Int, val description: String)

    @Volatile
    private var packages: JSONObject? = null

    fun lookup(context: Context, packageName: String): Entry? {
        val map = packages ?: synchronized(this) {
            packages ?: runCatching {
                context.assets.open("uad.json").bufferedReader().use { JSONObject(it.readText()) }.getJSONObject("packages")
            }.getOrDefault(JSONObject()).also { packages = it }
        }
        val arr = map.optJSONArray(packageName) ?: return null
        return Entry(arr.optInt(0), arr.optString(1))
    }
}
