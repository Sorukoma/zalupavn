package com.sarakuma.zalupavn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.util.Log
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import com.sarakuma.zalupavn.BuildConfig
import kotlinx.coroutines.*
import mobile.Mobile  // 🔥 Твой пакет

// 🔥 Если интерфейс называется не mobile.LogWriter — раскомментируй нужный вариант ниже:
// import mobile.LogWriter
// import mobile.SocketProtector
// import mobile.MobileLogWriter  // иногда генерится с префиксом

class OLCRTCService : LifecycleService() {

    companion object {
        private const val TAG = "OLCRTC"
        private const val NOTIF_ID = 1001
        private const val CHANNEL_ID = "olcrtc_tunnel"
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    var isReady: Boolean = false
        private set
    var lastError: String? = null
        private set

    inner class LocalBinder : Binder() {
        fun getService(): OLCRTCService = this@OLCRTCService
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        setupMobile()
    }

    private fun setupMobile() {
        Mobile.setDebug(BuildConfig.DEBUG)
        Mobile.setTransport("datachannel")
        Mobile.setDNS("1.1.1.1:53")
        Mobile.setVP8Options(60, 8)

        // 🔥 ВАРИАНТ 1: если LogWriter — отдельный класс в пакете mobile (самый частый случай)
        Mobile.setLogWriter(object : mobile.LogWriter {
            override fun writeLog(p0: String?) {
                p0?.let { msg -> Log.d(TAG, "[Go] $msg") }
            }
        })

        // 🔥 ВАРИАНТ 2: если это функциональный интерфейс (раскомментируй, если Вариант 1 не компилится)
        /*
        Mobile.setLogWriter { msg ->
            Log.d(TAG, "[Go] ${msg ?: ""}")
        }
        */

        // 🔥 ВАРИАНТ 3: если класс с префиксом (редко, но бывает)
        /*
        Mobile.setLogWriter(object : MobileLogWriter {
            override fun writeLog(p0: String?) { /* ... */ }
        })
        */
    }

    fun startTunnel(
        carrier: String, roomID: String, clientID: String, keyHex: String,
        socksPort: Int = 10808, socksUser: String = "", socksPass: String = ""
    ) {
        if (Mobile.isRunning()) {
            Log.w(TAG, "Already running")
            return
        }

        scope.launch {
            try {
                // 🔥 Вызываем без присваивания — возвращает Unit
                Mobile.start(
                    carrier, roomID, clientID, keyHex,
                    socksPort.toLong(), socksUser, socksPass
                )

                // 🔥 Ждём готовности — тоже Unit
                Mobile.waitReady(15000L)

                // 🔥 Проверяем статус через isRunning()
                if (Mobile.isRunning()) {
                    isReady = true
                    showNotification("Туннель активен", "SOCKS5: 127.0.0.1:$socksPort")
                    Log.i(TAG, "✓ Tunnel ready")
                } else {
                    lastError = "Failed to start (check logs)"
                    Log.e(TAG, "Tunnel failed to start")
                    stopSelf()
                }
            } catch (e: Exception) {
                lastError = e.message
                Log.e(TAG, "Crash in startTunnel: ${e.message}", e)
                stopSelf()
            }
        }
    }

    fun stopTunnel() {
        scope.launch {
            Mobile.stop()
            isReady = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Log.i(TAG, "✓ Tunnel stopped")
        }
    }

    suspend fun checkConnection(
        carrier: String,
        roomID: String,
        clientID: String,
        keyHex: String,
        timeoutMs: Int = 8000
    ): Result<Long> = withContext(Dispatchers.IO) {
        try {
            // 🔥 check() возвращает Long (elapsed ms) или отрицательное значение при ошибке
            val elapsed: Long = Mobile.check(
                carrier,
                "vp8channel",  // transport
                roomID,
                clientID,
                keyHex,
                10809L,        // testPort as Long
                timeoutMs.toLong(),
                60L,           // fps as Long
                8L             // batchSize as Long
            )
            if (elapsed >= 0L) Result.success(elapsed)
            else Result.failure(Exception("Check failed: elapsed=$elapsed"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, "OLCRTC Tunnel", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Статус туннеля olcRTC"
            setSound(null, null)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun showNotification(title: String, text: String) {
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()

        // 🔥 startForeground() — это то, что делает сервис "форегроундным"
        startForeground(NOTIF_ID, notif)
    }


    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onDestroy() {
        scope.cancel()
        Mobile.stop()
        super.onDestroy()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand called")

        // 🔥 Создаём канал уведомлений (если ещё не создан)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel()
        }

        // 🔥 Показываем уведомление — ОБЯЗАТЕЛЬНО для Foreground Service
        showNotification("Туннель готовится...", "Инициализация...")

        // Возвращаем START_STICKY — чтобы сервис перезапустился, если его убьют
        return START_STICKY
    }
}