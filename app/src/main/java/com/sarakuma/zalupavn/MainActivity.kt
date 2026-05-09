package com.sarakuma.zalupavn

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "ZAUPAVN_UI"
        private const val PREFS_NAME = "olcrtc_prefs"
        private const val KEY_ROOM_ID = "room_id"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_KEY_HEX = "key_hex"
    }

    // Виджеты
    private lateinit var tvStatus: TextView
    private lateinit var etRoomId: EditText
    private lateinit var etClientId: EditText
    private lateinit var etKeyHex: EditText
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnCheck: Button
    private lateinit var tvLog: TextView

    private lateinit var manager: OLCRTCManager
    private lateinit var prefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Инициализация виджетов
        tvStatus = findViewById(R.id.tvStatus)
        etRoomId = findViewById(R.id.etRoomId)
        etClientId = findViewById(R.id.etClientId)
        etKeyHex = findViewById(R.id.etKeyHex)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnCheck = findViewById(R.id.btnCheck)
        tvLog = findViewById(R.id.tvLog)

        // SharedPreferences для сохранения данных
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // Загружаем сохранённые данные
        loadSavedConfig()

        // Инициализация менеджера
        manager = OLCRTCManager(this)

        // Подписка на статусы
        manager.onStatusChanged = { status ->
            tvStatus.text = status
            appendLog("Status: $status")
        }

        // Биндим сервис
        manager.bind(this)

        // Кнопка "Запустить"
        btnStart.setOnClickListener {
            val roomId = etRoomId.text.toString().trim()
            val clientId = etClientId.text.toString().trim()
            val keyHex = etKeyHex.text.toString().trim()

            // Валидация
            if (roomId.isEmpty()) {
                etRoomId.error = "Введите Room ID"
                appendLog("Error: Room ID is empty")
                return@setOnClickListener
            }
            if (clientId.isEmpty()) {
                etClientId.error = "Введите Client ID"
                appendLog("Error: Client ID is empty")
                return@setOnClickListener
            }
            if (keyHex.length != 64 || !keyHex.matches(Regex("[0-9a-fA-F]+"))) {
                etKeyHex.error = "Должно быть 64 hex символа"
                appendLog("Error: Invalid keyHex (must be 64 hex chars)")
                return@setOnClickListener
            }

            // Сохраняем данные
            saveConfig(roomId, clientId, keyHex)

            val config = TunnelConfig(
                carrier = "wbstream",
                roomID = roomId,
                clientID = clientId,
                keyHex = keyHex
            )

            lifecycleScope.launch {
                manager.start(config)
                appendLog("Start requested for room: $roomId")
            }
        }

        // Кнопка "Остановить"
        btnStop.setOnClickListener {
            manager.stop()
            appendLog("Stop requested")
        }

        // Кнопка "Проверить"
        btnCheck.setOnClickListener {
            val roomId = etRoomId.text.toString().trim()
            val clientId = etClientId.text.toString().trim()
            val keyHex = etKeyHex.text.toString().trim()

            if (keyHex.length != 64) {
                Toast.makeText(this, "Введите корректный ключ", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val config = TunnelConfig(
                carrier = "wbstream",
                roomID = roomId,
                clientID = clientId,
                keyHex = keyHex
            )

            lifecycleScope.launch {
                appendLog("Checking connection...")
                manager.check(config).onSuccess { elapsed ->
                    tvStatus.text = "✓ Ping: ${elapsed}ms"
                    appendLog("Check OK: ${elapsed}ms")
                }.onFailure { err ->
                    tvStatus.text = "✗ ${err.message}"
                    appendLog("Check failed: ${err.message}")
                }
            }
        }
    }

    // Сохранение конфигурации
    private fun saveConfig(roomId: String, clientId: String, keyHex: String) {
        prefs.edit().apply {
            putString(KEY_ROOM_ID, roomId)
            putString(KEY_CLIENT_ID, clientId)
            putString(KEY_KEY_HEX, keyHex)
            apply()
        }
        appendLog("Config saved")
    }

    // Загрузка сохранённой конфигурации
    private fun loadSavedConfig() {
        val roomId = prefs.getString(KEY_ROOM_ID, "") ?: ""
        val clientId = prefs.getString(KEY_CLIENT_ID, "") ?: ""
        val keyHex = prefs.getString(KEY_KEY_HEX, "") ?: ""

        etRoomId.setText(roomId)
        etClientId.setText(clientId)
        etKeyHex.setText(keyHex)

        if (roomId.isNotEmpty()) {
            appendLog("Loaded saved config for room: $roomId")
        }
    }

    // Добавление записи в лог
    private fun appendLog(message: String) {
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        tvLog.append("\n[$timestamp] $message")

        // Прокрутка вниз
        tvLog.post {
            tvLog.scrollTo(0, tvLog.bottom)
        }
    }

    override fun onDestroy() {
        manager.unbind()
        super.onDestroy()
    }
}