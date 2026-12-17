package com.radarix.app

import java.net.URI

data class Channel(
    val name: String,
    val url: String,
    val region: String = "Custom",
    val categories: List<String> = listOf("Direct"),
) {
    val hosted
        get() = region != "Custom"

    fun matches(query: String, area: String, category: String) =
        (area == "All regions" || region.startsWith(area)) &&
            (category == "All" || category in categories) &&
            "$name $region ${categories.joinToString(" ")}".contains(query.trim(), true)
}

fun validStream(url: String) =
    runCatching {
            val uri = URI(url)
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null &&
                (uri.port == -1 || uri.port in 1..65535) &&
                !uri.host.endsWith("broadcastify.com", true)
        }
        .getOrDefault(false)

private fun feed(id: Int, name: String, region: String, vararg tags: String) =
    Channel(name, "https://www.broadcastify.com/listen/feed/$id", region, tags.toList())

val directory =
    listOf(
        feed(29429, "Ambulance and Fire Rescue NSW", "Australia · NSW", "Ambulance", "Fire"),
        feed(41370, "NSW RFS · Western Sydney", "Australia · NSW", "Fire"),
        feed(47557, "Illawarra Fire & Ambulance", "Australia · NSW", "Fire", "Ambulance"),
        feed(6543, "Far South Coast Marine and Beach", "Australia · NSW", "Marine"),
        feed(26259, "VK2RMB · Manly-Warringah", "Australia · NSW", "Amateur"),
        feed(24820, "Fire Rescue Victoria", "Australia · Victoria", "Fire"),
        feed(20657, "VK3RIR · Bendigo Repeater", "Australia · Victoria", "Amateur"),
        feed(40865, "Police · Rockhampton, Yeppoon & Emu Park", "Australia · Queensland", "Police"),
        feed(6352, "Cairns Airport (YBCS)", "Australia · Queensland", "Aviation"),
        feed(42983, "Brisbane Centre & Mackay Tower", "Australia · Queensland", "Aviation"),
        feed(38448, "Mount Gambier and Districts Fire", "Australia · South Australia", "Fire"),
        feed(
            21738,
            "Pittsburgh Police, Fire and EMS",
            "USA · Pennsylvania",
            "Police",
            "Fire",
            "Ambulance",
        ),
        feed(
            26933,
            "Buffalo Police, Fire and EMS",
            "USA · New York",
            "Police",
            "Fire",
            "Ambulance",
        ),
        feed(5688, "Sacramento County Sheriff and City Police", "USA · California", "Police"),
        feed(5725, "Des Moines Police Dispatch 1", "USA · Iowa", "Police"),
    )
