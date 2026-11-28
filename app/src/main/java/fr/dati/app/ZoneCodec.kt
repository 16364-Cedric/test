package fr.dati.app

import fr.dati.core.GeoPoint
import fr.dati.core.RiskZone
import fr.dati.core.ZoneShape
import org.json.JSONArray
import org.json.JSONObject

/** Conversion JSON des zones à risque créées sur le téléphone. */
object ZoneCodec {
    /** Les zones mal formées sont ignorées plutôt que de faire échouer tout le lot. */
    fun parse(json: String): List<RiskZone> {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> runCatching { zone(array.getJSONObject(i)) }.getOrNull() }
    }

    private fun zone(o: JSONObject): RiskZone {
        val shape = when (o.getString("type")) {
            "circle" -> ZoneShape.Circle(point(o.getJSONObject("center")), o.getDouble("radius"))
            "polygon" -> {
                val points = o.getJSONArray("points")
                ZoneShape.Polygon((0 until points.length()).map { point(points.getJSONObject(it)) })
            }
            else -> throw IllegalArgumentException("Type de zone inconnu")
        }
        return RiskZone(
            id = o.getString("id"),
            name = o.getString("name"),
            shape = shape,
            maxDwellMs = (o.getDouble("maxMinutes") * 60_000).toLong(),
        )
    }

    private fun point(o: JSONObject) = GeoPoint(o.getDouble("lat"), o.getDouble("lon"))

    fun encode(zones: List<RiskZone>): String = JSONArray().apply {
        for (zone in zones) {
            val o = JSONObject()
                .put("id", zone.id)
                .put("name", zone.name)
                .put("maxMinutes", zone.maxDwellMs / 60_000.0)
            when (val shape = zone.shape) {
                is ZoneShape.Circle -> o.put("type", "circle").put("center", json(shape.center)).put("radius", shape.radiusM)
                is ZoneShape.Polygon -> o.put("type", "polygon").put("points", JSONArray(shape.points.map(::json)))
            }
            put(o)
        }
    }.toString()

    private fun json(p: GeoPoint) = JSONObject().put("lat", p.lat).put("lon", p.lon)
}
