package com.sarakuma.zalupavn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class OLCRTCManager(private val context: Context) {

    companion object {
        private const val TAG = "OLCRTC_Manager"
    }

    private var service: OLCRTCService? = null
    private var isBound = false
    private var isConnecting = false

    // 🔥 Callback для статуса (вызывается из UI-потока)
    var onStatusChanged: ((String) -> Unit)? = null
    var onReadyChanged: ((Boolean) -> Unit)? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            Log.d(TAG, "✓ Service connected")
            val localBinder = binder as OLCRTCService.LocalBinder
            service = localBinder.getService()
            isBound = true
            isConnecting = false

            // Сообщаем, что сервис готов
            onStatusChanged?.invoke("Готов к работе")
            onReadyChanged?.invoke(true)

            // Если был запрос на подключение — выполняем
            pendingVpnConfig?.let { config ->
                pendingVpnConfig = null
                startTunnelWithVPN(config)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.d(TAG, "✗ Service disconnected")
            service = null
            isBound = false
            isConnecting = false
            onStatusChanged?.invoke("Сервис отключен")
            onReadyChanged?.invoke(false)
        }
    }

    // 🔥 Pending config для VPN — если bind ещё не завершён
    private var pendingVpnConfig: TunnelConfig? = null

    // 🔥 Бинд с корректной обработкой запуска сервиса
    fun bind(lifecycleOwner: LifecycleOwner) {
        if (isBound || isConnecting) {
            Log.w(TAG, "Already bound or connecting")
            return
        }

        Log.d(TAG, "Binding to service...")
        isConnecting = true
        onStatusChanged?.invoke("Подключение к сервису...")

        val intent = Intent(context, OLCRTCService::class.java)

        // Запускаем сервис (Foreground для Android 8.0+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }

        // Биндим
        val bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        if (!bound) {
            Log.e(TAG, "bindService() returned false")
            isConnecting = false
            onStatusChanged?.invoke("Ошибка: не удалось подключиться к сервису")
            onReadyChanged?.invoke(false)
        }

        // 🔥 Надёжный таймаут вместо фиксированного delay
        lifecycleOwner.lifecycleScope.launch {
            var attempts = 0
            while (attempts < 30 && !isBound) { // 30 * 200ms = 6 секунд макс
                delay(200)
                attempts++
            }
            if (!isBound && !isConnecting) {
                Log.e(TAG, "Service bind timeout after ${attempts * 200}ms")
                onStatusChanged?.invoke("Ошибка: таймаут подключения")
                onReadyChanged?.invoke(false)
            }
        }
    }

    fun unbind() {
        if (isBound || isConnecting) {
            try {
                context.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Service already unbound: ${e.message}")
            }
            isBound = false
            isConnecting = false
            service = null
            pendingVpnConfig = null
            Log.d(TAG, "Unbound from service")
            onStatusChanged?.invoke("Отключено")
            onReadyChanged?.invoke(false)
        }
    }

    // 🔥 Обычный запуск (прокси-режим)
    fun startTunnel(config: TunnelConfig) {
        if (!isBound || service == null) {
            Log.e(TAG, "Cannot start: service not bound")
            onStatusChanged?.invoke("Ошибка: сервис не подключен")
            return
        }

        // Валидация keyHex
        if (config.keyHex.length != 64 || !config.keyHex.matches(Regex("[0-9a-fA-F]+"))) {
            val err = "keyHex must be 64 hex characters"
            Log.e(TAG, err)
            onStatusChanged?.invoke("Ошибка: $err")
            return
        }

        Log.d(TAG, "Starting tunnel: room=${config.roomID}, client=${config.clientID}")
        try {
            service?.startTunnel(
                config.carrier, config.roomID, config.clientID, config.keyHex,
                config.socksPort, config.socksUser, config.socksPass
            )
            onStatusChanged?.invoke("Запуск туннеля...")
        } catch (e: Exception) {
            Log.e(TAG, "startTunnel crashed: ${e.message}", e)
            onStatusChanged?.invoke("Ошибка: ${e.message ?: "неизвестная"}")
        }
    }

    fun stopTunnel() {
        if (!isBound || service == null) {
            onStatusChanged?.invoke("Не подключено")
            return
        }
        try {
            service?.stopTunnel()
            onStatusChanged?.invoke("Остановлено")
        } catch (e: Exception) {
            Log.e(TAG, "stopTunnel crashed: ${e.message}", e)
            onStatusChanged?.invoke("Ошибка при остановке")
        }
    }

    // 🔥 🔥 🔥 ЗАПУСК ВПН-РЕЖИМА (весь трафик через туннель) 🔥 🔥 🔥
    fun startTunnelWithVPN(config: TunnelConfig) {
        if (!isBound || service == null) {
            // Сервис ещё не подключился — сохраняем конфиг и ждём
            Log.w(TAG, "Service not ready, queuing VPN start")
            pendingVpnConfig = config
            onStatusChanged?.invoke("Ожидание сервиса...")
            return
        }

        // Валидация
        if (config.keyHex.length != 64 || !config.keyHex.matches(Regex("[0-9a-fA-F]+"))) {
            val err = "keyHex must be 64 hex characters"
            Log.e(TAG, err)
            onStatusChanged?.invoke("Ошибка: $err")
            return
        }

        Log.d(TAG, "Starting VPN tunnel: room=${config.roomID}")
        try {
            // 🔥 Передаём ВСЕ параметры, включая socksPort/user/pass
            service?.startTunnelWithVPN(
                config.carrier, config.roomID, config.clientID, config.keyHex,
                config.socksPort,  // ← Важно!
                config.socksUser,  // ← Важно!
                config.socksPass   // ← Важно!
            )
            onStatusChanged?.invoke("Запуск VPN...")
        } catch (e: Exception) {
            Log.e(TAG, "startTunnelWithVPN crashed: ${e.message}", e)
            onStatusChanged?.invoke("Ошибка VPN: ${e.message ?: "неизвестная"}")
        }
    }

    fun stopTunnelWithVPN() {
        if (!isBound || service == null) {
            onStatusChanged?.invoke("Не подключено")
            return
        }
        try {
            service?.stopTunnelWithVPN()
            onStatusChanged?.invoke("VPN остановлен")
        } catch (e: Exception) {
            Log.e(TAG, "stopTunnelWithVPN crashed: ${e.message}", e)
            onStatusChanged?.invoke("Ошибка при остановке VPN")
        }
    }

    // 🔥 Статус сервиса (для UI)
    fun isReady(): Boolean = service?.isReady == true && isBound
    fun lastError(): String? = service?.lastError

    // 🔥 Проверка соединения (заглушка, если в сервисе нет checkConnection)
    suspend fun checkConnection(config: TunnelConfig): Result<Long> {
        return try {
            // Если в OLCRTCService есть метод checkConnection — раскомментируй:
            // val rtt = service?.checkConnection(config.carrier, config.roomID, config.clientID, config.keyHex)
            // Result.success(rtt ?: -1L)

            // Заглушка: возвращаем успех, если сервис готов
            if (isReady()) {
                Result.success(0L)
            } else {
                Result.failure(Exception("Service not ready"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "checkConnection failed: ${e.message}")
            Result.failure(e)
        }
    }
}

// 🔥 Data class для конфига
data class TunnelConfig(
    val carrier: String,
    val roomID: String,
    val clientID: String,
    val keyHex: String,        // 64-char hex string
    val socksPort: Int = 10808,
    val socksUser: String = "",
    val socksPass: String = ""
) {
    // 🔥 Валидация при создании (опционально)
    init {
        require(keyHex.length == 64) { "keyHex must be 64 characters" }
        require(keyHex.matches(Regex("[0-9a-fA-F]+"))) { "keyHex must be hexadecimal" }
    }
}