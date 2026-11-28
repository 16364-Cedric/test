package fr.dati.core

import java.net.URLDecoder

/**
 * Configuration poussée par l'entreprise, via un QR code (`dati://config?...`) ou un outil de
 * gestion de flotte (MDM). Chaque champ absent laisse le réglage existant inchangé.
 */
data class DeploymentConfig(
    val userName: String? = null,
    val contacts: List<String>? = null,
    val checkInMinutes: Int? = null,
    val preAlarmSeconds: Int? = null,
    val immobilitySeconds: Int? = null,
    val verticalitySeconds: Int? = null,
    val batteryThresholdPercent: Int? = null,
    val batteryCriticalPercent: Int? = null,
    val fallDetection: Boolean? = null,
    val fallSensitivity: FallSensitivity? = null,
    val callFirstContact: Boolean? = null,
    /** Chaîne d'appels lors d'une alarme : 1er, 2e et 3e numéro appelés. */
    val callNumber: String? = null,
    val callNumber2: String? = null,
    val callNumber3: String? = null,
    /** SMS aux contacts au début et à la fin de chaque poste. */
    val shiftSms: Boolean? = null,
    val powerButtonSos: Boolean? = null,
    /** Mot de passe administrateur à définir sur le téléphone (jamais conservé en clair). */
    val adminPassword: String? = null,
) {
    val isEmpty: Boolean get() = this == DeploymentConfig()

    companion object {
        const val KEY_NAME = "name"
        const val KEY_CONTACTS = "contacts"
        const val KEY_CHECK_IN = "checkin"
        const val KEY_PRE_ALARM = "prealarm"
        const val KEY_IMMOBILITY = "immobility"
        const val KEY_VERTICALITY = "verticality"
        const val KEY_BATTERY = "battery"
        const val KEY_BATTERY_CRITICAL = "batterycritical"
        const val KEY_FALL = "fall"
        const val KEY_SENSITIVITY = "sensitivity"
        const val KEY_CALL = "call"
        const val KEY_CALL_NUMBER = "callnumber"
        const val KEY_CALL_NUMBER_2 = "callnumber2"
        const val KEY_CALL_NUMBER_3 = "callnumber3"
        const val KEY_SHIFT_SMS = "shiftsms"
        const val KEY_POWER_SOS = "powersos"
        const val KEY_ADMIN = "admin"

        /**
         * Lit un lien de configuration : `dati://config?…`, ou un lien web portant les paramètres
         * dans son fragment (`https://…#…`). Les clés inconnues (dont `server` et `token` des
         * anciens liens de supervision) sont ignorées.
         */
        fun fromLink(link: String): DeploymentConfig {
            val trimmed = link.trim()
            val query = when {
                '#' in trimmed -> trimmed.substringAfter('#')
                '?' in trimmed -> trimmed.substringAfter('?')
                else -> throw IllegalArgumentException("Lien de configuration invalide")
            }
            return fromQuery(query)
        }

        /** Lit la partie requête d'un lien `dati://config?...`. */
        fun fromQuery(query: String): DeploymentConfig = fromMap(
            query.split('&').filter { it.isNotEmpty() }.associate { pair ->
                val key = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                decode(key) to decode(value)
            }
        )

        /**
         * @throws IllegalArgumentException si une valeur est invalide : une configuration douteuse
         * (par exemple un numéro mal formé) est refusée en bloc plutôt qu'appliquée à moitié.
         */
        fun fromMap(values: Map<String, String>): DeploymentConfig {
            fun text(key: String) = values[key]?.trim()?.takeIf { it.isNotEmpty() }

            fun int(key: String, min: Int, max: Int = Int.MAX_VALUE) = text(key)?.let {
                val n = requireNotNull(it.toIntOrNull()) { "$key : nombre attendu" }
                require(n in min..max) { "$key : doit être compris entre $min et $max" }
                n
            }

            fun callNumber(key: String) = text(key)?.let {
                requireNotNull(PhoneNumbers.normalize(it)) { "Numéro d'appel invalide : $it" }
            }

            fun bool(key: String) = text(key)?.lowercase()?.let {
                when (it) {
                    "1", "true", "oui", "yes" -> true
                    "0", "false", "non", "no" -> false
                    else -> throw IllegalArgumentException("$key : oui/non attendu")
                }
            }

            return DeploymentConfig(
                userName = text(KEY_NAME),
                contacts = text(KEY_CONTACTS)?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }?.map {
                    requireNotNull(PhoneNumbers.normalize(it)) { "Numéro invalide : $it" }
                },
                checkInMinutes = int(KEY_CHECK_IN, 0),
                preAlarmSeconds = int(KEY_PRE_ALARM, 10),
                immobilitySeconds = int(KEY_IMMOBILITY, 0),
                verticalitySeconds = int(KEY_VERTICALITY, 0),
                batteryThresholdPercent = int(KEY_BATTERY, 0, 90),
                batteryCriticalPercent = int(KEY_BATTERY_CRITICAL, 0, 90),
                fallDetection = bool(KEY_FALL),
                fallSensitivity = text(KEY_SENSITIVITY)?.let {
                    requireNotNull(FallSensitivity.entries.find { s -> s.name.equals(it, ignoreCase = true) }) {
                        "Sensibilité inconnue : $it"
                    }
                },
                callFirstContact = bool(KEY_CALL),
                callNumber = callNumber(KEY_CALL_NUMBER),
                callNumber2 = callNumber(KEY_CALL_NUMBER_2),
                callNumber3 = callNumber(KEY_CALL_NUMBER_3),
                powerButtonSos = bool(KEY_POWER_SOS),
                shiftSms = bool(KEY_SHIFT_SMS),
                adminPassword = text(KEY_ADMIN)?.also {
                    require(it.length >= AdminPassword.MIN_LENGTH) {
                        "Mot de passe administrateur : au moins ${AdminPassword.MIN_LENGTH} caractères"
                    }
                },
            )
        }

        // Surcharge prenant le nom du jeu de caractères : celle prenant un Charset n'existe qu'à partir d'Android 13.
        private fun decode(s: String): String = URLDecoder.decode(s, "UTF-8")
    }
}
