package com.radarix.app

import java.net.URI

data class Channel(
    val name: String,
    val url: String,
    val region: String = "Custom",
    val categories: List<String> = listOf("Direct"),
    val provider: String = "Broadcastify",
    val externalId: String? = null,
    val coverage: Coverage? = null,
) {
    val id by lazy {
        if (hosted) externalId ?: url.substringAfterLast("/")
        else
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(url.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
    val city
        get() = places[id]?.name

    val hosted
        get() = externalId != null || region != "Custom"

    fun matches(query: String, area: String, category: String) =
        (area == "All regions" || region.startsWith(area)) &&
            (category == "All" || category in categories) &&
            "$name $region ${city.orEmpty()} ${categories.joinToString(" ")}"
                .contains(query.trim(), true)
}

fun validStream(url: String) =
    runCatching {
            require(url.length <= 2048)
            val uri = URI(url)
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null &&
                (uri.port == -1 || uri.port in 1..65535) &&
                !uri.host.trimEnd('.').endsWith("broadcastify.com", true)
        }
        .getOrDefault(false)

private fun feed(id: Int, name: String, region: String, vararg tags: String) =
    Channel(name, "https://www.broadcastify.com/listen/feed/$id", region, tags.toList())

fun interface FeedProvider {
    fun cached(): List<Channel>
}

object Broadcastify : FeedProvider {
    override fun cached() =
        listOf(
            feed(
                29429,
                "Ambulance and Fire Rescue NSW",
                "Australia · NSW",
                "Ambulance",
                "Fire",
                "Rescue",
            ),
            feed(45849, "Newcastle Emergency Services", "Australia · NSW", "Emergency services"),
            feed(44263, "Hunter, Mid Coast Fire, SES and Rail", "Australia · NSW", "Fire", "Rail"),
            feed(28956, "NOAA Weather Radio Quad Cities WXJ73", "USA · Illinois", "Weather"),
            feed(41370, "NSW RFS · Western Sydney", "Australia · NSW", "Fire"),
            feed(47557, "Illawarra Fire & Ambulance", "Australia · NSW", "Fire", "Ambulance"),
            feed(6543, "Far South Coast Marine and Beach", "Australia · NSW", "Marine"),
            feed(26259, "VK2RMB · Manly-Warringah", "Australia · NSW", "Amateur"),
            feed(24820, "Fire Rescue Victoria", "Australia · Victoria", "Fire", "Rescue"),
            feed(20657, "VK3RIR · Bendigo Repeater", "Australia · Victoria", "Amateur"),
            feed(
                40865,
                "Police · Rockhampton, Yeppoon & Emu Park",
                "Australia · Queensland",
                "Police",
            ),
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
}

val directory = Broadcastify.cached()
val regions =
    (listOf("All regions", "Australia", "USA") +
            listOf(
                    "NSW",
                    "Victoria",
                    "Queensland",
                    "South Australia",
                    "Western Australia",
                    "Tasmania",
                    "Northern Territory",
                    "ACT",
                )
                .map { "Australia · $it" } +
            directory.map { it.region } +
            "Custom")
        .distinct()

data class Place(val name: String, val lat: Double, val lon: Double)

val places =
    mapOf(
        "41370" to Place("Sydney", -33.871373, 151.212548),
        "20657" to Place("Bendigo", -36.759993, 144.280020),
        "40865" to Place("Rockhampton", -23.363911, 150.520001),
        "6352" to Place("Cairns", -16.887840, 145.763331),
        "42983" to Place("Mackay", -21.143892, 149.150007),
        "38448" to Place("Mount Gambier", -37.831348, 140.765041),
        "21738" to Place("Pittsburgh", 40.431945, -80.001931),
        "26933" to Place("Buffalo", 42.881924, -78.881948),
        "5688" to Place("Sacramento", 38.576967, -121.471984),
        "5725" to Place("Des Moines", 41.57998, -93.619981),
    )
