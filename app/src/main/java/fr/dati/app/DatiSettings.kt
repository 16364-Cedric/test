package fr.dati.app

import android.content.Context
import androidx.core.content.edit
import fr.dati.core.AdminPassword
import fr.dati.core.AlertAck
import fr.dati.core.DatiConfig
import fr.dati.core.DeploymentConfig
import fr.dati.core.FallSensitivity
import fr.dati.core.RiskZone

/** Préférences de l'utilisateur, stockées localement sur le téléphone. */
class DatiSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("dati", Context.MODE_PRIVATE)

    init {
        // Réglages de l'ancien serveur de supervision, retiré en 0.7.0.
        if (prefs.contains(OLD_KEY_SERVER) || prefs.contains(OLD_KEY_ZONES)) {
            prefs.edit { OLD_KEYS.forEach(::remove) }
        }
    }

    var userName: String
        get() = prefs.getString(KEY_NAME, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_NAME, value.trim()) }

    /** Numéros des personnes à prévenir, dans l'ordre de priorité. */
    var contacts: List<String>
        get() = prefs.getString(KEY_CONTACTS, "").orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        set(value) = prefs.edit { putString(KEY_CONTACTS, value.joinToString("\n")) }

    /** Intervalle de confirmation de présence en minutes, 0 pour désactiver. */
    var checkInMinutes: Int
        get() = prefs.getInt(KEY_CHECK_IN, 30)
        set(value) = prefs.edit { putInt(KEY_CHECK_IN, value.coerceAtLeast(0)) }

    var preAlarmSeconds: Int
        get() = prefs.getInt(KEY_PRE_ALARM, 30)
        set(value) = prefs.edit { putInt(KEY_PRE_ALARM, value.coerceAtLeast(MIN_PRE_ALARM_SECONDS)) }

    /** Durée d'immobilité avant pré-alarme en secondes, 0 pour désactiver. */
    var immobilitySeconds: Int
        get() = prefs.getInt(KEY_IMMOBILITY, 120)
        set(value) = prefs.edit { putInt(KEY_IMMOBILITY, value.coerceAtLeast(0)) }

    /** Durée en secondes d'inclinaison avant pré-alarme de perte de verticalité, 0 pour désactiver. */
    var verticalitySeconds: Int
        get() = prefs.getInt(KEY_VERTICALITY, 0)
        set(value) = prefs.edit { putInt(KEY_VERTICALITY, value.coerceAtLeast(0)) }

    /** Seuil d'alerte batterie en pourcentage, 0 pour désactiver. */
    var batteryThresholdPercent: Int
        get() = prefs.getInt(KEY_BATTERY, 20)
        set(value) = prefs.edit { putInt(KEY_BATTERY, value.coerceIn(0, 90)) }

    /** Seuil de batterie critique en pourcentage (second palier), 0 pour désactiver. */
    var batteryCriticalPercent: Int
        get() = prefs.getInt(KEY_BATTERY_CRITICAL, 10)
        set(value) = prefs.edit { putInt(KEY_BATTERY_CRITICAL, value.coerceIn(0, 90)) }

    var fallDetection: Boolean
        get() = prefs.getBoolean(KEY_FALL, true)
        set(value) = prefs.edit { putBoolean(KEY_FALL, value) }

    var callFirstContact: Boolean
        get() = prefs.getBoolean(KEY_CALL, false)
        set(value) = prefs.edit { putBoolean(KEY_CALL, value) }

    /** Chaîne d'appels : 1er, 2e et 3e numéro appelés lors d'une alarme ; vide si non renseigné. */
    var callNumber: String
        get() = prefs.getString(KEY_CALL_NUMBER, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_CALL_NUMBER, value.trim()) }

    var callNumber2: String
        get() = prefs.getString(KEY_CALL_NUMBER_2, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_CALL_NUMBER_2, value.trim()) }

    var callNumber3: String
        get() = prefs.getString(KEY_CALL_NUMBER_3, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_CALL_NUMBER_3, value.trim()) }

    /**
     * Numéros appelés à tour de rôle pendant une alarme, dans l'ordre des trois champs ;
     * si aucun n'est renseigné, le premier contact SMS.
     */
    fun callTargets(): List<String> {
        if (!callFirstContact) return emptyList()
        val chain = listOf(callNumber, callNumber2, callNumber3).filter { it.isNotBlank() }
            .fold(mutableListOf<String>()) { acc, n -> acc.apply { if (none { AlertAck.sameNumber(it, n) }) add(n) } }
        return chain.ifEmpty { contacts.take(1) }
    }

    /** Vrai si [number] est un des contacts ou de la chaîne d'appels (réponse « OK » acceptée). */
    fun isKnownNumber(number: String): Boolean =
        (contacts + listOf(callNumber, callNumber2, callNumber3)).any { it.isNotBlank() && AlertAck.sameNumber(it, number) }

    /** SMS aux contacts au début et à la fin de chaque poste. */
    var shiftSms: Boolean
        get() = prefs.getBoolean(KEY_SHIFT_SMS, false)
        set(value) = prefs.edit { putBoolean(KEY_SHIFT_SMS, value) }

    /** Fin de poste annoncée (horloge murale, ms) ; 0 si aucune. */
    var shiftEndAt: Long
        get() = prefs.getLong(KEY_SHIFT_END, 0L)
        set(value) = prefs.edit { putLong(KEY_SHIFT_END, value) }

    /** Premier numéro appelé lors d'une alarme ; `null` si l'appel est désactivé. */
    fun callTarget(): String? = callTargets().firstOrNull()

    var fallSensitivity: FallSensitivity
        get() = FallSensitivity.entries.find { it.name == prefs.getString(KEY_SENSITIVITY, null) } ?: FallSensitivity.NORMAL
        set(value) = prefs.edit { putString(KEY_SENSITIVITY, value.name) }

    /** SOS par appuis rapides sur le bouton marche/arrêt. */
    var powerButtonSos: Boolean
        get() = prefs.getBoolean(KEY_POWER_SOS, true)
        set(value) = prefs.edit { putBoolean(KEY_POWER_SOS, value) }

    /** Zones à risque créées sur le téléphone (JSON). */
    var localZonesJson: String
        get() = prefs.getString(KEY_LOCAL_ZONES, "[]").orEmpty()
        set(value) = prefs.edit { putString(KEY_LOCAL_ZONES, value) }

    /** Empreinte du mot de passe administrateur (jamais le mot de passe lui-même) ; vide si aucun. */
    var adminPasswordHash: String
        get() = prefs.getString(KEY_ADMIN_HASH, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_ADMIN_HASH, value) }

    /** Empreinte de la dernière configuration MDM appliquée, pour ne pas la réappliquer à chaque fois. */
    var managedConfigFingerprint: String
        get() = prefs.getString(KEY_MDM_FINGERPRINT, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_MDM_FINGERPRINT, value) }

    /** Zones à risque créées sur le téléphone. */
    fun allZones(): List<RiskZone> = ZoneCodec.parse(localZonesJson)

    /** Heure (horloge murale) du dernier essai complet de la chaîne d'alerte, 0 si jamais. */
    var lastTestAt: Long
        get() = prefs.getLong(KEY_LAST_TEST, 0L)
        set(value) = prefs.edit { putLong(KEY_LAST_TEST, value) }

    /** Vrai tant que l'utilisateur n'a pas arrêté la surveillance (permet la reprise après un redémarrage du service). */
    var monitoringActive: Boolean
        get() = prefs.getBoolean(KEY_ACTIVE, false)
        set(value) = prefs.edit { putBoolean(KEY_ACTIVE, value) }

    fun displayName(context: Context): String = userName.ifBlank { context.getString(R.string.default_user_name) }

    /** Applique une configuration d'entreprise ; les champs absents ne changent pas. */
    fun apply(config: DeploymentConfig) {
        config.userName?.let { userName = it }
        config.contacts?.let { contacts = it }
        config.checkInMinutes?.let { checkInMinutes = it }
        config.preAlarmSeconds?.let { preAlarmSeconds = it }
        config.immobilitySeconds?.let { immobilitySeconds = it }
        config.verticalitySeconds?.let { verticalitySeconds = it }
        config.batteryThresholdPercent?.let { batteryThresholdPercent = it }
        config.batteryCriticalPercent?.let { batteryCriticalPercent = it }
        config.fallDetection?.let { fallDetection = it }
        config.fallSensitivity?.let { fallSensitivity = it }
        config.callFirstContact?.let { callFirstContact = it }
        config.callNumber?.let { callNumber = it }
        config.callNumber2?.let { callNumber2 = it }
        config.callNumber3?.let { callNumber3 = it }
        config.shiftSms?.let { shiftSms = it }
        config.powerButtonSos?.let { powerButtonSos = it }
        config.adminPassword?.let { adminPasswordHash = AdminPassword.hash(it) }
    }

    fun toConfig() = DatiConfig(
        checkInIntervalMs = checkInMinutes.takeIf { it > 0 }?.let { it * 60_000L },
        preAlarmDurationMs = preAlarmSeconds.coerceAtLeast(MIN_PRE_ALARM_SECONDS) * 1_000L,
    )

    companion object {
        const val MIN_PRE_ALARM_SECONDS = 10

        private const val KEY_NAME = "user_name"
        private const val KEY_CONTACTS = "contacts"
        private const val KEY_CHECK_IN = "check_in_minutes"
        private const val KEY_PRE_ALARM = "pre_alarm_seconds"
        private const val KEY_IMMOBILITY = "immobility_seconds"
        private const val KEY_VERTICALITY = "verticality_seconds"
        private const val KEY_BATTERY = "battery_threshold"
        private const val KEY_BATTERY_CRITICAL = "battery_critical"
        private const val KEY_FALL = "fall_detection"
        private const val KEY_CALL = "call_first_contact"
        private const val KEY_CALL_NUMBER = "call_number"
        private const val KEY_CALL_NUMBER_2 = "call_number_2"
        private const val KEY_CALL_NUMBER_3 = "call_number_3"
        private const val KEY_SHIFT_SMS = "shift_sms"
        private const val KEY_SHIFT_END = "shift_end_at"
        private const val KEY_ACTIVE = "monitoring_active"
        private const val KEY_SENSITIVITY = "fall_sensitivity"
        private const val KEY_POWER_SOS = "power_button_sos"
        private const val KEY_LAST_TEST = "last_test_at"
        private const val KEY_LOCAL_ZONES = "local_zones_json"
        private const val KEY_ADMIN_HASH = "admin_password_hash"
        private const val KEY_MDM_FINGERPRINT = "mdm_fingerprint"

        private const val OLD_KEY_SERVER = "server_url"
        private const val OLD_KEY_ZONES = "zones_json"
        private val OLD_KEYS = listOf(OLD_KEY_SERVER, "device_token", OLD_KEY_ZONES, "zones_version")
    }
}
