package com.sarakuma.zalupavn

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.VpnService
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {
    companion object {
        private const val TAG = "ZAUPAVN_UI"
        private const val PREFS_NAME = "olcrtc_prefs"
        private const val KEY_ROOM_ID = "room_id"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_KEY_HEX = "key_hex"
    }

    // 🔥 Activity Result API для VPN-разрешения (замена startActivityForResult)
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            appendLog("✅ VPN разрешение получено!")
            Toast.makeText(this, "VPN активирован", Toast.LENGTH_SHORT).show()

            // Перезапускаем VPN с сохранённым конфигом
            pendingVpnConfig?.let { config ->
                lifecycleScope.launch {
                    // Небольшая задержка для стабильности
                    kotlinx.coroutines.delay(300)
                    startVpnWithConfig(config)
                    appendLog("🔄 VPN перезапущен с разрешением")
                }
            } ?: run {
                Log.w(TAG, "pendingVpnConfig is null after permission granted")
                Toast.makeText(this, "Ошибка: конфигурация не найдена", Toast.LENGTH_SHORT).show()
            }
        } else {
            appendLog("❌ VPN разрешение ОТКЛОНЕНО")
            Toast.makeText(this, "VPN не запущен: доступ запрещён", Toast.LENGTH_LONG).show()
            pendingVpnConfig = null
            updateVpnButtons(enabled = true)
        }
    }

    // Виджеты
    private lateinit var tvStatus: TextView
    private lateinit var etRoomId: EditText
    private lateinit var etClientId: EditText
    private lateinit var etKeyHex: EditText
    private lateinit var tvLog: TextView

    // Кнопки SOCKS5
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnCheck: Button

    // 🔥 Кнопки VPN
    private lateinit var btnStartVPN: Button
    private lateinit var btnStopVPN: Button

    private lateinit var manager: OLCRTCManager
    private lateinit var prefs: SharedPreferences

    // 🔥 Временное хранение конфига для VPN после получения разрешения
    private var pendingVpnConfig: TunnelConfig? = null
    private var isVpnStarting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Инициализация виджетов
        initViews()

        // SharedPreferences
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadSavedConfig()

        // Менеджер
        manager = OLCRTCManager(this)
        setupManagerCallbacks()
        manager.bind(this)

        // 🔥 Настройка кликов на кнопки
        setupClickListeners()

        // Логируем старт
        Log.d(TAG, "MainActivity created")
        appendLog("📱 Приложение запущено")
    }

    private fun initViews() {
        tvStatus = findViewById(R.id.tvStatus)
        etRoomId = findViewById(R.id.etRoomId)
        etClientId = findViewById(R.id.etClientId)
        etKeyHex = findViewById(R.id.etKeyHex)
        tvLog = findViewById(R.id.tvLog)

        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnCheck = findViewById(R.id.btnCheck)

        btnStartVPN = findViewById(R.id.btnStartVPN)
        btnStopVPN = findViewById(R.id.btnStopVPN)
    }

    private fun setupManagerCallbacks() {
        manager.onStatusChanged = { status ->
            runOnUiThread {
                tvStatus.text = status
                appendLog("📡 $status")
            }
        }
        manager.onReadyChanged = { ready ->
            runOnUiThread {
                updateButtonsState(ready)
            }
        }
    }

    private fun setupClickListeners() {
        // 🔹 Кнопка "Запустить SOCKS5"
        btnStart.setOnClickListener {
            val config = validateAndBuildConfig() ?: return@setOnClickListener
            saveConfig(config)

            lifecycleScope.launch {
                try {
                    manager.startTunnel(config)
                    appendLog("🚀 SOCKS5 запуск...")
                } catch (e: Exception) {
                    Log.e(TAG, "startTunnel failed: ${e.message}", e)
                    appendLog("❌ Ошибка: ${e.message ?: "неизвестная"}")
                    Toast.makeText(this@MainActivity, "Ошибка запуска: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // 🔹 Кнопка "Запустить VPN (весь трафик)"
        btnStartVPN.setOnClickListener {
            val config = validateAndBuildConfig() ?: return@setOnClickListener
            saveConfig(config)

            // Проверяем, нужно ли запрашивать разрешение
            val prepareIntent = VpnService.prepare(this@MainActivity)

            if (prepareIntent != null) {
                // 🔥 Требуется системное разрешение — запускаем диалог
                appendLog("🔐 Запрос системного разрешения VPN...")
                pendingVpnConfig = config
                isVpnStarting = true
                updateVpnButtons(enabled = false)

                // 🔥 Используем современный Activity Result API
                vpnPermissionLauncher.launch(prepareIntent)
            } else {
                // Разрешение уже есть — запускаем сразу
                appendLog("✅ Разрешение уже есть, запускаем VPN...")
                startVpnWithConfig(config)
            }
        }

        // 🔹 Кнопка "Остановить SOCKS5"
        btnStop.setOnClickListener {
            lifecycleScope.launch {
                manager.stopTunnel()
                appendLog("⏹️ SOCKS5 остановлен")
            }
        }

        // 🔹 Кнопка "Остановить VPN"
        btnStopVPN.setOnClickListener {
            lifecycleScope.launch {
                manager.stopTunnelWithVPN()
                pendingVpnConfig = null
                isVpnStarting = false
                appendLog("⏹️ VPN остановлен")
                updateVpnButtons(enabled = true)
            }
        }

        // 🔹 Кнопка "Проверить соединение"
        btnCheck.setOnClickListener {
            val config = validateAndBuildConfig() ?: return@setOnClickListener

            lifecycleScope.launch {
                appendLog("🔍 Проверка соединения...")
                manager.checkConnection(config)
                    .onSuccess { elapsed ->
                        runOnUiThread {
                            tvStatus.text = "✓ Ping: ${elapsed}ms"
                            appendLog("✅ Check OK: ${elapsed}ms")
                        }
                    }
                    .onFailure { err ->
                        runOnUiThread {
                            tvStatus.text = "✗ ${err.message}"
                            appendLog("❌ Check failed: ${err.message}")
                            Toast.makeText(this@MainActivity, "Ошибка: ${err.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
            }
        }
    }

    // 🔥 Запуск VPN с конфигом (внутренний метод)
    private fun startVpnWithConfig(config: TunnelConfig) {
        lifecycleScope.launch {
            try {
                // 🔥 Передаём ВСЕ параметры, включая socksPort/User/Pass
                manager.startTunnelWithVPN(
                    config.copy(
                        socksPort = 10808,  // Можно вынести в настройки
                        socksUser = "",
                        socksPass = ""
                    )
                )
                appendLog("🚀 VPN запуск...")
            } catch (e: Exception) {
                Log.e(TAG, "startTunnelWithVPN failed: ${e.message}", e)
                appendLog("❌ Ошибка VPN: ${e.message ?: "неизвестная"}")
                Toast.makeText(this@MainActivity, "Ошибка VPN: ${e.message}", Toast.LENGTH_LONG).show()
                pendingVpnConfig = null
                isVpnStarting = false
                updateVpnButtons(enabled = true)
            }
        }
    }

    // 🔥 Валидация и сборка конфига
    private fun validateAndBuildConfig(): TunnelConfig? {
        val roomId = etRoomId.text.toString().trim()
        val clientId = etClientId.text.toString().trim()
        val keyHex = etKeyHex.text.toString().trim()

        if (roomId.isEmpty()) {
            etRoomId.error = "Введите Room ID"
            etRoomId.requestFocus()
            return null
        }
        if (clientId.isEmpty()) {
            etClientId.error = "Введите Client ID"
            etClientId.requestFocus()
            return null
        }
        if (keyHex.length != 64) {
            etKeyHex.error = "Должно быть ровно 64 hex-символа"
            etKeyHex.requestFocus()
            return null
        }
        if (!keyHex.matches(Regex("[0-9a-fA-F]+"))) {
            etKeyHex.error = "Только цифры и a-f"
            etKeyHex.requestFocus()
            return null
        }

        return TunnelConfig(
            carrier = "wbstream",  // Или из настроек
            roomID = roomId,
            clientID = clientId,
            keyHex = keyHex,
            socksPort = 10808,
            socksUser = "",
            socksPass = ""
        )
    }

    // 🔥 Сохранение конфига в SharedPreferences
    private fun saveConfig(config: TunnelConfig) {
        prefs.edit().apply {
            putString(KEY_ROOM_ID, config.roomID)
            putString(KEY_CLIENT_ID, config.clientID)
            putString(KEY_KEY_HEX, config.keyHex)
            apply()
        }
        appendLog("💾 Конфигурация сохранена")
    }

    // 🔥 Загрузка сохранённого конфига
    private fun loadSavedConfig() {
        val roomId = prefs.getString(KEY_ROOM_ID, "") ?: ""
        val clientId = prefs.getString(KEY_CLIENT_ID, "") ?: ""
        val keyHex = prefs.getString(KEY_KEY_HEX, "") ?: ""

        etRoomId.setText(roomId)
        etClientId.setText(clientId)
        etKeyHex.setText(keyHex)

        if (roomId.isNotEmpty() && clientId.isNotEmpty() && keyHex.isNotEmpty()) {
            appendLog("📦 Загружена сохранённая конфигурация")
        }
    }

    // 🔥 Обновление состояния кнопок
    private fun updateButtonsState(ready: Boolean) {
        btnStart.isEnabled = ready
        btnStop.isEnabled = ready
        btnCheck.isEnabled = ready
        btnStartVPN.isEnabled = ready && !isVpnStarting
        // btnStopVPN всегда доступен, если VPN может быть запущен
    }

    // 🔥 Обновление кнопок VPN
    private fun updateVpnButtons(enabled: Boolean) {
        btnStartVPN.isEnabled = enabled
        btnStopVPN.isEnabled = !enabled && manager.isReady()
    }

    // 🔥 Логирование в UI (безопасно из любого потока)
    private fun appendLog(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        val logLine = "\n[$timestamp] $message"

        runOnUiThread {
            tvLog.append(logLine)
            // Авто-скролл вниз
            tvLog.post {
                tvLog.scrollTo(0, tvLog.bottom)
                // Или, если нужно гарантировать видимость последней строки:
                // tvLog.layout?.let { tvLog.scrollTo(0, it.height) }

            }
        }

        // Дублируем в Logcat для отладки
        Log.d(TAG, message)
    }

    // 🔥 Обработка нового Intent (если активность уже запущена)
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // Можно добавить обработку глубоких ссылок или уведомлений
        Log.d(TAG, "onNewIntent: $intent")
    }

    // 🔥 Очистка ресурсов
    override fun onDestroy() {
        Log.d(TAG, "MainActivity onDestroy")
        manager.unbind()
        pendingVpnConfig = null
        super.onDestroy()
    }

    // 🔥 Обработка нажатия "Назад" — не закрывать, а сворачивать
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Если VPN активен — спрашиваем подтверждение
        if (manager.isReady()) {
            Toast.makeText(this, "VPN активен: используйте уведомление для управления", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)  // Сворачиваем, не закрываем
        } else {
            super.onBackPressed()
        }
    }
}