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
        private const val TAG = "OLCRTC_Manager"  // 🔥 Вот он, TAG
    }

    private var service: OLCRTCService? = null
    private var isBound = false

    // 🔥 Callback для статуса
    var onStatusChanged: ((String) -> Unit)? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            Log.d(TAG, "✓ Service connected")
            val localBinder = binder as OLCRTCService.LocalBinder
            service = localBinder.getService()
            isBound = true
            onStatusChanged?.invoke("Готов к работе")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.d(TAG, "✗ Service disconnected")
            service = null
            isBound = false
            onStatusChanged?.invoke("Сервис отключен")
        }
    }

    // 🔥 Правильный бинд с запуском Foreground Service
    fun bind(lifecycleOwner: LifecycleOwner) {
        Log.d(TAG, "Binding to service...")

        val intent = Intent(context, OLCRTCService::class.java)

        // На Android 8.0+ нужно сначала запустить сервис
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }

        // Потом биндим
        context.bindService(intent, connection, Context.BIND_AUTO_CREATE)

        // Ждём подключения
        lifecycleOwner.lifecycleScope.launch {
            delay(1000)  // 🔥 Импорт kotlinx.coroutines.delay
            if (!isBound) {
                Log.e(TAG, "Service not bound after delay!")
                onStatusChanged?.invoke("Ошибка: Service not bound")  // 🔥 onStatusChanged определён выше
            }
        }
    }

    fun unbind() {
        if (isBound) {
            context.unbindService(connection)
            isBound = false
            service = null
            Log.d(TAG, "Unbound from service")
        }
    }

    fun start(config: TunnelConfig) {
        if (!isBound) {
            Log.e(TAG, "Cannot start: service not bound")
            onStatusChanged?.invoke("Ошибка: Service not bound")
            return
        }

        require(config.keyHex.length == 64 && config.keyHex.matches(Regex("[0-9a-fA-F]+"))) {
            "keyHex must be 64 hex characters"
        }

        Log.d(TAG, "Starting tunnel...")
        service?.startTunnel(
            config.carrier, config.roomID, config.clientID, config.keyHex,
            config.socksPort, config.socksUser, config.socksPass
        )
        onStatusChanged?.invoke("Запуск...")
    }

    fun stop() {
        if (!isBound) {
            onStatusChanged?.invoke("Не подключено")
            return
        }
        service?.stopTunnel()
        onStatusChanged?.invoke("Остановлено")
    }

    suspend fun check(config: TunnelConfig): Result<Long> {
        return service?.checkConnection(
            config.carrier, config.roomID, config.clientID, config.keyHex
        ) ?: Result.failure(Exception("Service unavailable"))
    }
}

// 🔥 Data class для конфига — должна быть в том же файле или импортирована
data class TunnelConfig(
    val carrier: String,
    val roomID: String,
    val clientID: String,
    val keyHex: String,  // 64-char hex
    val socksPort: Int = 10808,
    val socksUser: String = "",
    val socksPass: String = ""
)