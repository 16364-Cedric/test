package fr.dati.app

import fr.dati.core.DatiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** État courant publié par [DatiService] et observé par l'interface. */
object DatiStatus {
    private val mutableState = MutableStateFlow<DatiState>(DatiState.Idle)
    val state: StateFlow<DatiState> = mutableState.asStateFlow()

    /** Disponibilité du réseau (mobile ou Internet) pendant la surveillance ; `null` hors surveillance. */
    @Volatile
    var networkAvailable: Boolean? = null

    /** Zone à risque où se trouve le salarié : nom, entrée (horloge monotone), durée maximale. */
    data class ZonePresence(val name: String, val sinceMs: Long, val maxDwellMs: Long)

    @Volatile
    var zonePresence: ZonePresence? = null

    /** Précision affichée avec la cause de l'alarme en cours (nom de la zone…). */
    @Volatile
    var alarmDetail: String? = null

    /** Horodatage de la dernière alarme pour laquelle un appel a déjà été passé. */
    @Volatile
    var lastCalledAlarmAt: Long? = null

    internal fun publish(state: DatiState) {
        mutableState.value = state
    }
}
