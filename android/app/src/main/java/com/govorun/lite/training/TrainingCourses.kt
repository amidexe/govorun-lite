// SPDX-License-Identifier: GPL-3.0-only
package com.govorun.lite.training

import org.json.JSONArray
import org.json.JSONObject
import ru.govorun.keyboard.ui.TowerCourse
import ru.govorun.keyboard.ui.SharedTower
import ru.govorun.keyboard.ui.TrainingCatalog

internal data class CourseOffer(val latest: TowerCourse, val tickets: Map<String, String>)

internal fun JSONObject.course(base: String, packaged: Int): TowerCourse {
    val sequence = getJSONArray("order")
    require(sequence.length() == TrainingCatalog.MAX_WORDS / 4)
    val ids = List(sequence.length()) { sequence.get(it) as Int }
    return TowerCourse.parse(base, packaged, getString("revision"), getString("text"), ids,
        if (has("page")) get("page") as Int else null, if (has("proof")) get("proof") as String else null)
}

internal fun JSONObject.offer(base: String, packaged: Int): CourseOffer? {
    if (!has("course")) return null
    return try {
        val fields = getJSONObject("course")
        val latest = fields.course(base, packaged)
        val issued = fields.getJSONObject("tickets")
        require(issued.length() in 1..32 && issued.has(latest.revision))
        val tickets = issued.keys().asSequence().associateWith { key ->
            val ticket = issued.getString(key)
            require(key.length == 20 && ticket.length == 100 && ticket.startsWith(key) &&
                ticket.all { it in "0123456789abcdef" })
            ticket
        }
        CourseOffer(latest, tickets)
    } catch (_: IllegalArgumentException) {
        throw GameUnavailable(412)
    } catch (_: ClassCastException) {
        throw GameUnavailable(412)
    } catch (_: org.json.JSONException) {
        throw GameUnavailable(412)
    }
}

// Save the public prompts, never the temporary ticket. A refreshed ticket
// must match the exact edition already used by the encrypted outbox.
internal fun TowerCourse.checkpoint() = JSONObject()
    .put("revision", revision).put("text", text).put("order", JSONArray(order)).put("offset", offset)
    .put("page", page).put("proof", proof)
    .put("labels", JSONObject(labels.mapKeys { it.key.toString() }))

internal data class GameReceipt(val next: Int, val tower: SharedTower?)

internal fun JSONObject.sharedTower(): SharedTower? {
    if (!has("tower")) return null
    return try {
        val fields = getJSONObject("tower")
        SharedTower(fields.get("stage") as Int, fields.get("goal") as Int, fields.get("total") as Int,
            fields.get("open") as Boolean,
            if (fields.has("previous")) fields.get("previous") as String else null)
    } catch (_: IllegalArgumentException) {
        throw GameUnavailable(409)
    } catch (_: ClassCastException) {
        throw GameUnavailable(409)
    } catch (_: org.json.JSONException) {
        throw GameUnavailable(409)
    }
}
