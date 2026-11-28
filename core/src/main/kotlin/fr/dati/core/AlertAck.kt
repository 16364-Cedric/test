package fr.dati.core

/** Prise en charge d'une alerte par la réponse SMS d'un contact (« OK »). */
object AlertAck {
    private val ACK_WORDS = setOf("ok", "oui", "pec", "pris", "recu", "reçu", "arrive", "j'arrive")

    /** Vrai si le SMS commence par un mot de prise en charge (« OK », « ok j'arrive », « Pris »…). */
    fun isAck(body: String): Boolean {
        val first = body.trim().lowercase()
            .split(Regex("""[\s,.;:!?]+"""))
            .firstOrNull { it.isNotEmpty() } ?: return false
        return first in ACK_WORDS
    }

    /**
     * Compare deux numéros malgré les écritures différentes (+33 6… / 06…) : les 9 derniers
     * chiffres suffisent pour les numéros français et restent stricts ailleurs.
     */
    fun sameNumber(a: String, b: String): Boolean {
        val da = a.filter(Char::isDigit)
        val db = b.filter(Char::isDigit)
        if (da.length < 6 || db.length < 6) return false
        val n = minOf(9, da.length, db.length)
        return da.takeLast(n) == db.takeLast(n)
    }
}
