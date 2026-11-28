package fr.dati.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import fr.dati.core.AlarmReason
import fr.dati.core.AlertAck
import fr.dati.core.BatteryWatcher
import fr.dati.core.CallCascade
import fr.dati.core.DatiState
import fr.dati.core.DatiStateMachine
import fr.dati.core.FallDetector
import fr.dati.core.GeoPoint
import fr.dati.core.ImmobilityDetector
import fr.dati.core.NetworkLossTracker
import fr.dati.core.PressSequenceDetector
import fr.dati.core.ShiftWatch
import fr.dati.core.VerticalityDetector
import fr.dati.core.ZoneDwellTracker
import kotlin.math.sqrt

/**
 * Service au premier plan qui surveille l'utilisateur en continu, même écran éteint :
 * accéléromètre et gyroscope (chute, immobilité), suivi GPS, échéances de confirmation,
 * verticalité, temps de présence en zone à risque, bouton marche/arrêt (SOS), batterie, réseau,
 * alertes par SMS.
 */
class DatiService : Service(), SensorEventListener {
    private lateinit var settings: DatiSettings
    private lateinit var machine: DatiStateMachine
    private lateinit var signal: AlarmSignal
    private lateinit var log: EventLog
    private lateinit var alertSender: AlertSender
    private lateinit var sensorManager: SensorManager
    private lateinit var networkMonitor: NetworkMonitor

    private val handler = Handler(Looper.getMainLooper())
    private var fallDetector = FallDetector()
    private var fallDetectionEnabled = true
    private var immobilityDetector: ImmobilityDetector? = null
    private var verticalityDetector: VerticalityDetector? = null
    private val batteryWatcher = BatteryWatcher(thresholdPercent = 20)
    private var networkLoss = NetworkLossTracker(NETWORK_GRACE_MS)
    private val zoneTracker = ZoneDwellTracker()
    private var trackingFast: Boolean? = null
    private val powerButton = PressSequenceDetector(requiredPresses = 4, windowMs = 3_000)
    private var powerButtonSosEnabled = true
    private var wakeLock: PowerManager.WakeLock? = null
    private var receiversRegistered = false
    private var smsReceiverRegistered = false
    private var callCascade: CallCascade? = null
    private var shiftWatch: ShiftWatch? = null

    private var lastReminderAt = 0L

    // Maintient une position récente pour les SMS d'alerte (lue via getLastKnownLocation) et
    // alimente le décompte du temps passé dans les zones à risque.
    private val locationTracker = locationListener { location ->
        val events = zoneTracker.onLocation(now(), GeoPoint(location.latitude, location.longitude), location.accuracy)
        events.forEach(::onZoneEvent)
    }

    private val ticker = object : Runnable {
        override fun run() {
            val now = now()
            machine.tick(now)
            networkLoss.tick(now)?.let(::onNetworkEvent)
            zoneTracker.tick(now).forEach(::onZoneEvent)
            refreshZonePresence()
            val state = machine.state
            if (state is DatiState.Alarm) stepCallCascade(now)
            shiftWatch?.tick(System.currentTimeMillis())?.let(::onShiftEvent)
            val acked = DatiStatus.ackedBy.value != null
            if (state is DatiState.Alarm && state.reason != AlarmReason.TEST && !acked && now - lastReminderAt >= REMINDER_INTERVAL_MS) {
                lastReminderAt = now
                alertSender.sendReminder()
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val percent = level * 100 / scale
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            batteryWatcher.onReading(percent, isCharging)?.let { onLowBattery(percent, critical = it == BatteryWatcher.Level.CRITICAL) }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Pendant un appel, le capteur de proximité allume et éteint l'écran : ce ne sont pas des appuis.
            val mode = getSystemService(AudioManager::class.java).mode
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) return
            if (powerButtonSosEnabled && powerButton.onPress(now())) {
                log.add("SOS déclenché par le bouton marche/arrêt")
                machine.onDetection(AlarmReason.SOS, now())
            }
        }
    }

    /** Réponses SMS des contacts : « OK » prend l'alerte en charge. */
    private val smsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
            messages.groupBy { it.originatingAddress.orEmpty() }.forEach { (from, parts) ->
                onSmsReceived(from, parts.joinToString("") { it.messageBody.orEmpty() })
            }
        }
    }

    private val shutdownReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            log.add("Extinction du téléphone pendant la surveillance")
            alertSender.sendShutdown()
        }
    }

    override fun onCreate() {
        super.onCreate()
        settings = DatiSettings(this)
        log = EventLog(this)
        machine = DatiStateMachine(settings.toConfig(), ::onStateChanged)
        signal = AlarmSignal(this)
        alertSender = AlertSender(this, settings, log)
        sensorManager = getSystemService(SensorManager::class.java)
        networkMonitor = NetworkMonitor(this) { available ->
            DatiStatus.networkAvailable = available
            networkLoss.onStatus(now(), available)?.let(::onNetworkEvent)
        }
        Notifications.createChannels(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startMonitoring(byUser = true)
            // Service relancé par le système après avoir été tué.
            null -> if (settings.monitoringActive) {
                log.add("Surveillance relancée par le système")
                startMonitoring(byUser = false)
            }
            ACTION_STOP -> stopMonitoring()
            ACTION_OK -> machine.confirmOk(now())
            ACTION_SOS -> machine.onDetection(AlarmReason.SOS, now())
            ACTION_TEST -> machine.onDetection(AlarmReason.TEST, now())
            ACTION_SILENCE -> signal.stop()
            ACTION_RELOAD -> reloadSettings()
        }
        if (machine.state == DatiState.Idle) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        releaseResources()
        machine.stop()
        super.onDestroy()
    }

    private fun startMonitoring(byUser: Boolean) {
        if (machine.state != DatiState.Idle) return
        ManagedConfig.apply(this, settings)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        try {
            ServiceCompat.startForeground(this, Notifications.MONITORING_ID, Notifications.monitoring(this, DatiState.Idle), type)
        } catch (e: Exception) {
            Log.e(TAG, "Impossible de démarrer la surveillance", e)
            log.add("Impossible de démarrer la surveillance : ${e.message}")
            settings.monitoringActive = false
            return
        }
        settings.monitoringActive = true

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dati:monitoring")
            .apply { acquire() }
        configureDetectors()
        for (type in listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
            sensorManager.getDefaultSensor(type)?.let { sensorManager.registerListener(this, it, SAMPLING_PERIOD_US) }
        }
        zoneTracker.reset()
        zoneTracker.zones = settings.allZones()
        startLocationTracking()
        registerReceivers()
        networkLoss = NetworkLossTracker(NETWORK_GRACE_MS)
        networkMonitor.start()
        machine.updateConfig(settings.toConfig(), now())
        machine.start(now())
        if (settings.shiftSms) {
            if (byUser) alertSender.sendShiftStart(settings.shiftEndAt)
            shiftWatch = settings.shiftEndAt.takeIf { it > 0 }?.let { ShiftWatch(it, SHIFT_OVERDUE_MS) }
        }
        handler.post(ticker)
    }

    private fun stopMonitoring() {
        settings.monitoringActive = false
        if (settings.shiftSms && machine.state != DatiState.Idle) alertSender.sendShiftEnd()
        settings.shiftEndAt = 0L
        releaseResources()
        machine.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun releaseResources() {
        handler.removeCallbacks(ticker)
        callCascade?.stop()
        callCascade = null
        shiftWatch = null
        Notifications.cancelInfo(this, Notifications.SHIFT_INFO_ID)
        sensorManager.unregisterListener(this)
        getSystemService(LocationManager::class.java).removeUpdates(locationTracker)
        trackingFast = null
        zoneTracker.reset()
        DatiStatus.zonePresence = null
        Notifications.cancelInfo(this, Notifications.ZONE_INFO_ID)
        networkMonitor.stop()
        DatiStatus.networkAvailable = null
        Notifications.cancelInfo(this, Notifications.NETWORK_INFO_ID)
        if (receiversRegistered) {
            unregisterReceiver(batteryReceiver)
            unregisterReceiver(screenReceiver)
            unregisterReceiver(shutdownReceiver)
            receiversRegistered = false
        }
        if (smsReceiverRegistered) {
            unregisterReceiver(smsReceiver)
            smsReceiverRegistered = false
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        alertSender.cancel()
        signal.stop()
    }

    private fun registerReceivers() {
        if (receiversRegistered) return
        val flags = ContextCompat.RECEIVER_NOT_EXPORTED
        ContextCompat.registerReceiver(this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), flags)
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            flags,
        )
        ContextCompat.registerReceiver(this, shutdownReceiver, IntentFilter(Intent.ACTION_SHUTDOWN), flags)
        receiversRegistered = true
        // SMS reçus : diffusés par la téléphonie, d'où l'export limité aux émetteurs autorisés.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED) {
            ContextCompat.registerReceiver(
                this,
                smsReceiver,
                IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION),
                Manifest.permission.BROADCAST_SMS,
                null,
                ContextCompat.RECEIVER_EXPORTED,
            )
            smsReceiverRegistered = true
        }
    }

    /** Suivi GPS ; plus fréquent quand des zones à risque sont définies. */
    @SuppressLint("MissingPermission")
    private fun startLocationTracking() {
        val fast = zoneTracker.zones.isNotEmpty()
        if (trackingFast == fast) return
        trackingFast = fast
        val locationManager = getSystemService(LocationManager::class.java)
        locationManager.removeUpdates(locationTracker)
        val interval = if (fast) ZONE_LOCATION_INTERVAL_MS else LOCATION_INTERVAL_MS
        val distance = if (fast) 0f else LOCATION_MIN_DISTANCE_M
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.requestLocationUpdates(provider, interval, distance, locationTracker, Looper.getMainLooper())
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Localisation non autorisée", e)
            }
        }
    }

    private fun reloadSettings() {
        configureDetectors()
        machine.updateConfig(settings.toConfig(), now())
        zoneTracker.zones = settings.allZones()
        startLocationTracking()
        log.add("Réglages rechargés")
    }

    private fun configureDetectors() {
        fallDetectionEnabled = settings.fallDetection
        fallDetector = FallDetector.withSensitivity(settings.fallSensitivity)
        immobilityDetector = settings.immobilitySeconds.takeIf { it > 0 }?.let { ImmobilityDetector(it * 1_000L) }
        verticalityDetector = settings.verticalitySeconds.takeIf { it > 0 }?.let { VerticalityDetector(it * 1_000L) }
        batteryWatcher.thresholdPercent = settings.batteryThresholdPercent
        batteryWatcher.criticalPercent = settings.batteryCriticalPercent
        powerButtonSosEnabled = settings.powerButtonSos
    }

    private fun onStateChanged(old: DatiState, new: DatiState) {
        DatiStatus.publish(new)
        log.add(describe(new))
        when (new) {
            DatiState.Idle -> {
                signal.stop()
                Notifications.cancelAlarm(this)
                DatiStatus.alarmDetail = null
                endAlarmFollowUp()
            }
            is DatiState.Monitoring -> {
                signal.stop()
                Notifications.cancelAlarm(this)
                Notifications.updateMonitoring(this, new)
                fallDetector.reset()
                immobilityDetector?.reset()
                verticalityDetector?.reset()
                zoneTracker.acknowledgeExceeded(now())
                DatiStatus.alarmDetail = null
                endAlarmFollowUp()
                if (old is DatiState.Alarm) alertSender.sendAllClear(wasTest = old.reason == AlarmReason.TEST)
            }
            is DatiState.PreAlarm -> {
                signal.start()
                Notifications.showAlarm(this, new)
            }
            is DatiState.Alarm -> {
                signal.start()
                Notifications.showAlarm(this, new)
                lastReminderAt = now()
                if (new.reason == AlarmReason.TEST) settings.lastTestAt = System.currentTimeMillis()
                alertSender.sendAlert(new.reason, DatiStatus.alarmDetail)
                DatiStatus.publishAck(null)
                val targets = settings.callTargets()
                callCascade = if (new.reason == AlarmReason.TEST) CallCascade(targets.take(1), maxCalls = 1)
                else CallCascade(targets, CALL_RETRY_MS, maxCalls = targets.size * CALL_ROUNDS)
                stepCallCascade(now())
            }
        }
    }

    private fun endAlarmFollowUp() {
        callCascade?.stop()
        callCascade = null
        DatiStatus.publishAck(null)
    }

    /**
     * Appels pendant une alarme : premier numéro tout de suite, puis les suivants tant que
     * personne n'a répondu « OK » par SMS (un seul appel pendant un essai). En haut-parleur,
     * pour que le salarié puisse être entendu. Passés par le service avec TelecomManager :
     * fonctionnent écran verrouillé, sans dépendre de l'écran d'alarme.
     */
    private fun stepCallCascade(now: Long) {
        val cascade = callCascade ?: return
        val mode = getSystemService(AudioManager::class.java).mode
        val inCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
        val number = cascade.next(now, inCall) ?: return
        placeCall(number, cascade.callsPlaced)
    }

    @SuppressLint("MissingPermission")
    private fun placeCall(number: String, rank: Int) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            log.add("Appel automatique impossible : appels non autorisés")
            callCascade?.stop()
            return
        }
        signal.stop() // la sonnerie couvrirait la conversation
        try {
            val extras = Bundle().apply { putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true) }
            getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), extras)
            log.add("Appel automatique n° $rank vers $number")
        } catch (e: Exception) {
            Log.e(TAG, "Appel automatique impossible", e)
            log.add("Appel automatique impossible : ${e.message}")
        }
    }

    /** Réponse SMS d'un contact pendant une alarme : « OK » vaut prise en charge. */
    private fun onSmsReceived(from: String, body: String) {
        val state = machine.state as? DatiState.Alarm ?: return
        if (DatiStatus.ackedBy.value != null) return
        if (!settings.isKnownNumber(from) || !AlertAck.isAck(body)) return
        log.add("Alerte prise en charge par $from (réponse SMS)")
        callCascade?.stop()
        DatiStatus.publishAck(from)
        Notifications.showAlarm(this, state, from)
        alertSender.sendAckNotices(from)
    }

    /** Fin de poste annoncée : rappel au salarié, puis information des contacts. */
    private fun onShiftEvent(event: ShiftWatch.Event) {
        when (event) {
            ShiftWatch.Event.END_REACHED -> {
                log.add("Heure de fin de poste atteinte")
                Notifications.showInfo(
                    this, Notifications.SHIFT_INFO_ID,
                    getString(R.string.shift_end_reached_title), getString(R.string.shift_end_reached_text),
                )
                signal.warn()
            }
            ShiftWatch.Event.OVERDUE -> {
                log.add("Fin de poste dépassée : contacts prévenus")
                alertSender.sendShiftOverdue(shiftWatch?.endAtMs ?: return)
            }
        }
    }

    private fun describe(state: DatiState) = when (state) {
        DatiState.Idle -> "Surveillance arrêtée"
        is DatiState.Monitoring -> "Surveillance active"
        is DatiState.PreAlarm -> "Pré-alarme : ${state.reason.label(this)}${DatiStatus.alarmDetail?.let { " ($it)" }.orEmpty()}"
        is DatiState.Alarm -> "ALARME : ${state.reason.label(this)}${DatiStatus.alarmDetail?.let { " ($it)" }.orEmpty()}"
    }

    /** Présence en zone à risque : information à l'entrée, avertissement, puis pré-alarme. */
    private fun onZoneEvent(event: ZoneDwellTracker.Event) {
        val zone = event.zone
        val minutes = zone.maxDwellMs / 60_000
        when (event) {
            is ZoneDwellTracker.Event.Entered -> {
                log.add("Entrée en zone à risque : ${zone.name}")
                Notifications.showInfo(
                    this, Notifications.ZONE_INFO_ID,
                    getString(R.string.zone_entered_title, zone.name), getString(R.string.zone_entered_text, minutes),
                )
            }
            is ZoneDwellTracker.Event.Warning -> {
                log.add("Zone ${zone.name} : temps maximal bientôt atteint")
                Notifications.showInfo(
                    this, Notifications.ZONE_INFO_ID,
                    getString(R.string.zone_warning_title, zone.name),
                    getString(R.string.zone_warning_text, (event.remainingMs / 1_000).coerceAtLeast(1)),
                )
                if (machine.state is DatiState.Monitoring) signal.buzz()
            }
            is ZoneDwellTracker.Event.Exceeded -> {
                log.add("Zone ${zone.name} : temps maximal dépassé")
                if (machine.state is DatiState.Monitoring) {
                    DatiStatus.alarmDetail = zone.name
                    machine.onDetection(AlarmReason.ZONE_TIME_EXCEEDED, now())
                }
            }
            is ZoneDwellTracker.Event.Left -> {
                log.add("Sortie de la zone ${zone.name} après ${formatDuration(event.durationMs)}")
                Notifications.cancelInfo(this, Notifications.ZONE_INFO_ID)
            }
        }
        refreshZonePresence()
    }

    private fun refreshZonePresence() {
        DatiStatus.zonePresence = zoneTracker.currentZones().firstOrNull()?.let { (zone, since) ->
            DatiStatus.ZonePresence(zone.name, since, zone.maxDwellMs)
        }
    }

    /** Batterie faible (premier palier) ou critique (second palier) : sonnerie et SMS. */
    private fun onLowBattery(percent: Int, critical: Boolean) {
        log.add(if (critical) "Batterie critique : $percent %" else "Batterie faible : $percent %")
        Notifications.showInfo(
            this,
            Notifications.BATTERY_INFO_ID,
            getString(if (critical) R.string.critical_battery_title else R.string.low_battery_title),
            getString(if (critical) R.string.critical_battery_text else R.string.low_battery_text, percent),
        )
        signal.warn()
        alertSender.sendLowBattery(percent, critical)
    }

    /**
     * Pendant une coupure, aucune alerte ne peut partir : on prévient le salarié pour qu'il
     * retrouve du réseau. Au retour du réseau, on informe les contacts si la coupure a été
     * longue, et on renvoie l'alarme en cours, qui n'a peut-être pas pu partir.
     */
    private fun onNetworkEvent(event: NetworkLossTracker.Event) {
        when (event) {
            is NetworkLossTracker.Event.Lost -> {
                log.add("Réseau perdu : les alertes ne peuvent plus partir")
                Notifications.showInfo(
                    this,
                    Notifications.NETWORK_INFO_ID,
                    getString(R.string.network_lost_title),
                    getString(R.string.network_lost_text),
                )
                signal.warn()
            }
            is NetworkLossTracker.Event.Restored -> {
                val minutes = event.durationMs / 60_000
                log.add("Réseau retrouvé après $minutes min")
                Notifications.cancelInfo(this, Notifications.NETWORK_INFO_ID)
                if (event.durationMs >= NETWORK_SMS_AFTER_MS) {
                    alertSender.sendNetworkRestored(System.currentTimeMillis() - event.durationMs, minutes)
                }
                val state = machine.state
                if (state is DatiState.Alarm && state.reason != AlarmReason.TEST) {
                    log.add("Renvoi de l'alarme en cours après la coupure")
                    alertSender.sendAlert(state.reason)
                    lastReminderAt = now()
                }
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (machine.state !is DatiState.Monitoring) return
        val (x, y, z) = event.values
        val timestampMs = event.timestamp / 1_000_000
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val g = SensorManager.GRAVITY_EARTH
                val magnitudeG = sqrt(x * x + y * y + z * z) / g
                when {
                    fallDetectionEnabled && fallDetector.onSample(timestampMs, magnitudeG) ->
                        machine.onDetection(AlarmReason.FALL, now())
                    immobilityDetector?.onAcceleration(timestampMs, x / g, y / g, z / g) == true ->
                        machine.onDetection(AlarmReason.IMMOBILITY, now())
                    verticalityDetector?.onAcceleration(timestampMs, x / g, y / g, z / g) == true ->
                        machine.onDetection(AlarmReason.LOSS_OF_VERTICALITY, now())
                }
            }
            Sensor.TYPE_GYROSCOPE ->
                if (immobilityDetector?.onRotation(timestampMs, x, y, z) == true) {
                    machine.onDetection(AlarmReason.IMMOBILITY, now())
                }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        const val ACTION_START = "fr.dati.app.action.START"
        const val ACTION_STOP = "fr.dati.app.action.STOP"
        const val ACTION_OK = "fr.dati.app.action.OK"
        const val ACTION_SOS = "fr.dati.app.action.SOS"
        const val ACTION_TEST = "fr.dati.app.action.TEST"
        const val ACTION_SILENCE = "fr.dati.app.action.SILENCE"
        const val ACTION_RELOAD = "fr.dati.app.action.RELOAD"

        private const val TAG = "DatiService"
        private const val TICK_MS = 1_000L
        private const val SAMPLING_PERIOD_US = 20_000 // 50 Hz
        private const val LOCATION_INTERVAL_MS = 30_000L
        private const val ZONE_LOCATION_INTERVAL_MS = 10_000L
        private const val LOCATION_MIN_DISTANCE_M = 10f
        private const val REMINDER_INTERVAL_MS = 5 * 60_000L
        private const val NETWORK_GRACE_MS = 60_000L
        private const val NETWORK_SMS_AFTER_MS = 15 * 60_000L
        private const val CALL_RETRY_MS = 150_000L
        private const val CALL_ROUNDS = 2
        private const val SHIFT_OVERDUE_MS = 15 * 60_000L

        /** Horloge monotone utilisée par la machine à états (insensible aux changements d'heure). */
        fun now(): Long = SystemClock.elapsedRealtime()

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, DatiService::class.java).setAction(ACTION_START))
        }

        fun send(context: Context, action: String) {
            context.startService(Intent(context, DatiService::class.java).setAction(action))
        }
    }
}
