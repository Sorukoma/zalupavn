package com.sarakuma.zalupavn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.github.xjasonlyu.tun2socks.Tun2Socks
import com.github.xjasonlyu.tun2socks.core.ProxyOptions
import kotlinx.coroutines.*
import mobile.Mobile

class ZalupaVpnService : VpnService() {

    companion object {
        private const val TAG = "ZalupaVpn"
        private const val NOTIF_ID = 1002
        private const val CHANNEL_ID = "zalupa_vpn_channel"
        
        // Локальный SOCKS5 сервер, который поднимает OLCRTC
        private const val SOCKS_HOST = "127.0.0.1"
        private const val SOCKS_PORT = 10808
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    
    private var vpnFd: ParcelFileDescriptor? = null
    private var isRunning = false

    inner class LocalBinder : Binder() {
        fun getService(): ZalupaVpnService = this@ZalupaVpnService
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

        Mobile.setLogWriter(object : mobile.LogWriter {
            override fun writeLog(p0: String?) {
                p0?.let { msg -> Log.d(TAG, "[Go] $msg") }
            }
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand called with intent: $intent")
        
        // Показываем уведомление
        showNotification("VPN активен", "Подключение...")

        // Запускаем VPN и туннель в фоне
        scope.launch {
            try {
                startVpn()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start VPN: ${e.message}", e)
                stopSelf()
            }
        }

        // Возвращаем START_STICKY для перезапуска при убийстве системы
        return START_STICKY
    }

    private suspend fun startVpn() = withContext(Dispatchers.IO) {
        if (isRunning) {
            Log.w(TAG, "VPN already running")
            return@withContext
        }

        // 1. Сначала запускаем OLCRTC (он поднимет локальный SOCKS5 на порту 10808)
        val roomId = intent?.getStringExtra("ROOM_ID") ?: ""
        val clientId = intent?.getStringExtra("CLIENT_ID") ?: ""
        val keyHex = intent?.getStringExtra("KEY_HEX") ?: ""
        val carrier = intent?.getStringExtra("CARRIER") ?: "wbstream"

        if (roomId.isEmpty() || clientId.isEmpty() || keyHex.isEmpty()) {
            Log.e(TAG, "Missing connection parameters")
            showNotification("Ошибка", "Нет параметров подключения")
            stopSelf()
            return@withContext
        }

        Log.i(TAG, "Starting OLCRTC tunnel...")
        try {
            Mobile.start(carrier, roomId, clientId, keyHex, SOCKS_PORT.toLong(), "", "")
            
            // Ждем готовности
            var waited = 0
            while (!Mobile.isRunning() && waited < 15000) {
                delay(100)
                waited += 100
            }

            if (!Mobile.isRunning()) {
                throw Exception("OLCRTC failed to start")
            }
            Log.i(TAG, "✓ OLCRTC tunnel ready")
        } catch (e: Exception) {
            Log.e(TAG, "OLCRTC start failed: ${e.message}", e)
            showNotification("Ошибка", "Не удалось запустить туннель")
            stopSelf()
            return@withContext
        }

        // 2. Создаем VPN интерфейс
        Log.i(TAG, "Setting up VPN interface...")
        val builder = Builder()
            .addAddress("10.0.0.1", 24)  // Локальный IP для VPN
            .addRoute("0.0.0.0", 0)      // Перенаправляем весь трафик
            .addDnsServer("10.0.0.2")    // DNS через VPN
            .setSession("ZalupaVPN")
            .setMtu(1500)
        
        // Добавляем приложения, которые НЕ должны идти через VPN (опционально)
        // builder.addDisallowedApplication("com.android.vending")

        vpnFd = builder.establish()
        if (vpnFd == null) {
            throw Exception("Failed to establish VPN connection")
        }
        Log.i(TAG, "✓ VPN interface established")

        // 3. Запускаем tun2socks, который будет читать пакеты из VPN и слать их в SOCKS5
        Log.i(TAG, "Starting tun2socks...")
        try {
            val proxyOptions = ProxyOptions.Builder()
                .setSocks5Host(SOCKS_HOST)
                .setSocks5Port(SOCKS_PORT)
                .build()

            Tun2Socks.start(vpnFd!!.fd, proxyOptions)
            Log.i(TAG, "✓ tun2socks started")
            
            isRunning = true
            showNotification("VPN активен", "Все приложения работают через OLCRTC")
        } catch (e: Exception) {
            Log.e(TAG, "tun2socks failed: ${e.message}", e)
            stopSelf()
        }
    }

    fun startWithParams(carrier: String, roomId: String, clientId: String, keyHex: String) {
        val intent = Intent(this, ZalupaVpnService::class.java).apply {
            putExtra("CARRIER", carrier)
            putExtra("ROOM_ID", roomId)
            putExtra("CLIENT_ID", clientId)
            putExtra("KEY_HEX", keyHex)
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    fun stopVpn() {
        scope.launch {
            try {
                // Останавливаем tun2socks
                Tun2Socks.stop()
                Log.i(TAG, "tun2socks stopped")
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping tun2socks: ${e.message}", e)
            }

            // Останавливаем OLCRTC
            try {
                Mobile.stop()
                Log.i(TAG, "OLCRTC stopped")
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping OLCRTC: ${e.message}", e)
            }

            // Закрываем VPN дескриптор
            vpnFd?.close()
            vpnFd = null
            isRunning = false

            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Log.i(TAG, "✓ VPN service stopped")
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, 
                "ZalupaVPN Service", 
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Статус VPN соединения"
                setSound(null, null)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun showNotification(title: String, text: String) {
        val pendingIntent = PendingIntent.getActivity(
            this, 
            0, 
            Intent(this, MainActivity::class.java), 
            PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()

        startForeground(NOTIF_ID, notif)
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy called")
        scope.cancel()
        stopVpn()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Log.d(TAG, "onTrimMemory: $level")
    }
}
