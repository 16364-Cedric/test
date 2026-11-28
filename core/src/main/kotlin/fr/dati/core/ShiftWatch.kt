package fr.dati.core

/**
 * Fin de poste annoncée aux contacts : à l'heure prévue, le salarié est invité à arrêter ou
 * prolonger la protection ; [overdueAfterMs] plus tard, les contacts sont prévenus.
 * Heures en horloge murale (ms), comme l'heure annoncée par SMS.
 */
class ShiftWatch(val endAtMs: Long, private val overdueAfterMs: Long = 15 * 60_000L) {
    enum class Event { END_REACHED, OVERDUE }

    private var endSignalled = false
    private var overdueSignalled = false

    fun tick(nowMs: Long): Event? = when {
        !endSignalled && nowMs >= endAtMs -> Event.END_REACHED.also { endSignalled = true }
        !overdueSignalled && nowMs >= endAtMs + overdueAfterMs -> Event.OVERDUE.also { overdueSignalled = true }
        else -> null
    }
}
