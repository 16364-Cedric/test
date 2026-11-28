package fr.dati.core

/**
 * Appels successifs pendant une alarme : le premier numéro tout de suite, puis le suivant
 * toutes les [retryMs] tant que personne n'a pris l'alerte en charge (réponse « OK » par SMS),
 * en reprenant la liste au début, dans la limite de [maxCalls] appels.
 * Un appel en cours repousse le suivant : on n'interrompt jamais une conversation.
 */
class CallCascade(
    private val targets: List<String>,
    private val retryMs: Long = 150_000,
    private val maxCalls: Int = 6,
) {
    private var calls = 0
    private var nextAtMs = 0L
    private var stopped = false

    /** Numéro à appeler maintenant, ou `null`. */
    fun next(nowMs: Long, inCall: Boolean): String? {
        if (stopped || targets.isEmpty() || calls >= maxCalls) return null
        if (inCall) {
            if (calls > 0) nextAtMs = maxOf(nextAtMs, nowMs + retryMs)
            return null
        }
        if (calls > 0 && nowMs < nextAtMs) return null
        val number = targets[calls % targets.size]
        calls++
        nextAtMs = nowMs + retryMs
        return number
    }

    /** Alerte prise en charge ou alarme arrêtée : plus aucun appel. */
    fun stop() {
        stopped = true
    }

    val callsPlaced: Int get() = calls
}
