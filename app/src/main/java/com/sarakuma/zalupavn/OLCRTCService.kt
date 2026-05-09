package com.sarakuma.zalupavn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.sarakuma.zalupavn.BuildConfig
import kotlinx.coroutines.*
import mobile.Mobile

class OLCRTCService : VpnService() {

    companion object {
        private const val TAG = "OLCRTC"
        private const val NOTIF_ID = 1001
        private const val CHANNEL_ID = "olcrtc_tunnel"
    }

    private var pendingConfig: TunnelConfig? = null
    private val binder = LocalBinder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // 🔥 TUN FD — сохраняем для закрытия
    private var tunFd: ParcelFileDescriptor? = null

    // 🔥 SocketProtector — защищает сокеты olcRTC от попадания в собственный туннель
    private val socketProtector = object : mobile.SocketProtector {
        override fun protect(fd: Long): Boolean {
            val result = this@OLCRTCService.protect(fd.toInt())
            Log.d("OLCRTC", "🛡️ protect(fd=$fd) = $result")  // ← Добавь это для отладки
            return result
        }
    }
    var isReady: Boolean = false; private set
    var lastError: String? = null; private set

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
        Mobile.setLogWriter(object : mobile.LogWriter {
            override fun writeLog(p0: String?) {
                p0?.let { msg -> Log.d(TAG, "[Go] $msg") }
            }
        })
    }

    // 🔥 Обычный запуск (без VPN) — для приложений с поддержкой прокси
    fun startTunnel(
        carrier: String, roomID: String, clientID: String, keyHex: String,
        socksPort: Int = 10808, socksUser: String = "", socksPass: String = ""
    ) {
        if (Mobile.isRunning()) { Log.w(TAG, "Already running"); return }
        scope.launch {
            try {
                Mobile.start(carrier, roomID, clientID, keyHex, socksPort.toLong(), socksUser, socksPass)
                Mobile.waitReady(15000L)
                if (Mobile.isRunning()) {
                    isReady = true
                    showNotification("Туннель активен", "SOCKS5: 127.0.0.1:$socksPort")
                } else { stopSelf() }
            } catch (e: Exception) {
                Log.e(TAG, "Crash: ${e.message}", e)
                lastError = e.message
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
        }
    }

    // 🔥 🔥 🔥 VPN-РЕЖИМ — ВЕСЬ трафик через туннель 🔥 🔥 🔥
    fun startTunnelWithVPN(
        carrier: String, roomID: String, clientID: String, keyHex: String,
        socksPort: Int = 10808, socksUser: String = "", socksPass: String = ""
    ) {
        if (Mobile.isRunning()) { Log.w(TAG, "Already running"); return }

        scope.launch {
            try {
                // 1. Проверяем разрешение на VPN
                val prepareIntent = prepare(this@OLCRTCService)
                if (prepareIntent != null) {
                    pendingConfig = TunnelConfig(carrier, roomID, clientID, keyHex, socksPort, socksUser, socksPass)
                    val activityIntent = Intent(this@OLCRTCService, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra("ACTION_REQUEST_VPN", true)
                        putExtra("VPN_PREPARE_INTENT", prepareIntent)
                    }
                    startActivity(activityIntent)
                    showNotification("Требуется разрешение", "Нажми 'Разрешить' в диалоге системы")
                    return@launch
                }

                // 2. Создаём TUN-интерфейс
                val tunMtu = 1500
                val builder = Builder()
                    .setSession("Zalupavn VPN")
                    .setMtu(tunMtu)
                    .addAddress("10.0.0.1", 32)           // Виртуальный адрес туннеля
                    .addRoute("0.0.0.0", 0)                // Весь трафик → TUN

                    .setBlocking(false)                    // Не блокировать поток

                // 🔥 Исключаем своё приложение (защита от закольцовки)
                excludeAppFromVpn(builder, packageName)

                val tunPfd = builder.establish()
                    ?: throw IllegalStateException("VpnService.establish() returned null — пользователь отклонил или нет прав")

                val tunFdInt = tunPfd.fd
                Log.i(TAG, "✓ TUN created: fd=$tunFdInt, MTU=$tunMtu")
                showNotification("VPN готовится...", "Инициализация tun2socks...")

                // 3. Устанавливаем SocketProtector ДО запуска всего остального
                Mobile.setProtector(socketProtector)
                Log.i(TAG, "✓ Socket protector installed")

                // 4. Конфигурируем tun2socks (Go-движок)
                // 🔥 Формат device: ОБЯЗАТЕЛЬНО "fd://<int>"
                // 🔥 Формат proxy: ОБЯЗАТЕЛЬНО "socks5://host:port"
                // 🔥 udpTimeoutMs: минимум 1000 для работы DNS
                val proxyAddr = "socks5://127.0.0.1:$socksPort"
                val insertErr = Mobile.tun2SocksInsert(
                    tunMtu.toLong(),          // 🔥 mtu: Int → Long
                    0L,                       // 🔥 mark: Int → Long
                    proxyAddr,                // String
                    "fd://$tunFdInt",         // String
                    if (BuildConfig.DEBUG) "debug" else "info", // String
                    "",                       // String
                    30_000L                   // Long (уже верно)
                )

                if (insertErr.isNotEmpty()) {
                    Log.e(TAG, "✗ tun2socks insert failed: $insertErr")
                    tunPfd.closeSilently()
                    lastError = "tun2socks config: $insertErr"
                    throw IllegalStateException("tun2socks config error: $insertErr")
                }
                Log.i(TAG, "✓ tun2socks configured")

                // 5. Запускаем olcrtc (SOCKS5-сервер) — ПОСЛЕ setProtector, ДО tun2socks Start
                Mobile.start(carrier, roomID, clientID, keyHex, socksPort.toLong(), socksUser, socksPass)
                Mobile.waitReady(30000L)
                if (!Mobile.isRunning()) {
                    Log.e(TAG, "✗ olcRTC failed to start")
                    Mobile.tun2SocksStop()
                    tunPfd.closeSilently()
                    throw IllegalStateException("olcRTC did not start")
                }
                Log.i(TAG, "✓ olcrtc SOCKS5 started on 127.0.0.1:$socksPort")

                // 6. Запускаем tun2socks-движок (форвардинг TUN → SOCKS5)
                val startErr = Mobile.tun2SocksStart()
                if (startErr.isNotEmpty()) {
                    Log.e(TAG, "✗ tun2socks start failed: $startErr")
                    Mobile.tun2SocksStop()
                    Mobile.stop()
                    tunPfd.closeSilently()
                    lastError = "tun2socks start: $startErr"
                    throw IllegalStateException("tun2socks start error: $startErr")
                }

                // 7. Сохраняем FD и завершаем
                tunFd = tunPfd
                isReady = true
                showNotification("🚀 VPN активен", "ВЕСЬ трафик через WebRTC-туннель")
                Log.i(TAG, "🚀 VPN TUNNEL READY: TUN=$tunFdInt, SOCKS5=$proxyAddr")

            } catch (e: Exception) {
                Log.e(TAG, "VPN crash: ${e.message}", e)
                lastError = e.message
                cleanupVpn()
                stopSelf()
            }
        }
    }

    // 🔥 Остановка VPN — ОБРАТНЫЙ ПОРЯДОК!
    fun stopTunnelWithVPN() {
        scope.launch {
            Log.i(TAG, "Stopping VPN tunnel...")

            // 1. Сначала останавливаем tun2socks (форвардинг)
            Mobile.tun2SocksStop()

            // 2. Потом останавливаем olcrtc (SOCKS5-сервер)
            Mobile.stop()

            // 3. Закрываем TUN FD
            cleanupVpn()

            isReady = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Log.i(TAG, "✓ VPN Tunnel stopped")
        }
    }

    // 🔥 Вспомогательные методы

    /** Безопасное закрытие TUN FD */
    private fun ParcelFileDescriptor?.closeSilently() {
        if (this != null) {
            try { close() } catch (_: Exception) {}
        }
    }

    /** Полная очистка VPN-ресурсов */
    private fun cleanupVpn() {
        tunFd?.closeSilently()
        tunFd = null
        pendingConfig = null
    }

    /** Исключение приложения из VPN через рефлексию (обходит проблемы компиляции на старых SDK) */
    @Suppress("SameParameterValue")
    private fun excludeAppFromVpn(builder: Builder, packageName: String) {
        var excluded = false

        // Способ 1: addExcludedApplication (Android 10+, может не работать на кастомных прошивках)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val method = Builder::class.java.getMethod("addExcludedApplication", String::class.java)
                method.invoke(builder, packageName)
                Log.d(TAG, "✓ Excluded $packageName via addExcludedApplication")
                excluded = true
            } catch (e: Exception) {
                Log.w(TAG, "addExcludedApplication failed: ${e.message}")
            }
        }

        // Способ 2: addDisallowedApplication (альтернатива, работает на многих устройствах)
        if (!excluded) {
            try {
                val method = Builder::class.java.getMethod("addDisallowedApplication", String::class.java)
                method.invoke(builder, packageName)
                Log.d(TAG, "✓ Excluded $packageName via addDisallowedApplication")
                excluded = true
            } catch (e: Exception) {
                Log.w(TAG, "addDisallowedApplication failed: ${e.message}")
            }
        }

        // Если ничего не сработало — логируем, но не фатально
        if (!excluded) {
            Log.w(TAG, "⚠ Could not exclude $packageName from VPN — трафик может закольцоваться")
        }
    }

    // 🔥 Стандартные методы Android Service

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onDestroy() {
        scope.cancel()
        cleanupVpn()
        Mobile.stop()  // На всякий случай
        super.onDestroy()
        Log.d(TAG, "Service destroyed")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand called")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) createNotificationChannel()
        showNotification("Туннель готовится...", "Инициализация...")
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Zalupavn Tunnel", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Статус VPN-туннеля"
                setSound(null, null)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun showNotification(title: String, text: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)  // 🔥 Убедись, что иконка есть!
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        startForeground(NOTIF_ID, notification)
    }
}