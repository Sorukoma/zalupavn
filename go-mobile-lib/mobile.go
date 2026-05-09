package mobile

import (
	// Импорт оригинального mobile пакета из olcrtc под псевдонимом rtc
	rtc "github.com/openlibrecommunity/olcrtc/mobile"

	// Импорт движка tun2socks
	"github.com/xjasonlyu/tun2socks/v2/engine"
)

// --- Обертки для OLCRTC ---

// SocketProtector интерфейс тот же
type SocketProtector = rtc.SocketProtector

// LogWriter интерфейс тот же
type LogWriter = rtc.LogWriter

// SetProtector вызывает оригинальную функцию
func SetProtector(p SocketProtector) {
	rtc.SetProtector(p)
}

// SetLogWriter вызывает оригинальную функцию
func SetLogWriter(w LogWriter) {
	rtc.SetLogWriter(w)
}

// Start запускает olcrtc
func Start(carrierName, roomID, clientID, keyHex string, socksPort int, socksUser, socksPass string) error {
	return rtc.Start(carrierName, roomID, clientID, keyHex, socksPort, socksUser, socksPass)
}

// Stop останавливает olcrtc
func Stop() {
	rtc.Stop()
}

// IsRunning проверяет статус
func IsRunning() bool {
	return rtc.IsRunning()
}

// WaitReady ждет готовности
func WaitReady(timeoutMillis int) error {
	return rtc.WaitReady(timeoutMillis)
}

// SetDebug включает отладку
func SetDebug(enabled bool) {
	rtc.SetDebug(enabled)
}

// --- Функции для Tun2Socks ---

// StartTun2Socks запускает VPN туннель
// fd: файловый дескриптор TUN интерфейса от Android VpnService
// socksAddr: адрес SOCKS5 прокси (например "127.0.0.1:10808")
func StartTun2Socks(fd int, socksAddr string) error {
	// Создаем ключ конфигурации
	key := &engine.Key{
		Proxy:  "socks5://" + socksAddr,
		Device: "fd://" + itoa(fd), // tun2socks поддерживает передачу fd через спец. синтаксис
		MTU:    1500,
		LogLevel: "info",
	}

	// Вставляем конфигурацию в движок
	engine.Insert(key)

	// Запускаем
	engine.Start()
    return nil
}

// StopTun2Socks останавливает VPN
func StopTun2Socks() {
	engine.Stop()
}

// Вспомогательная функция (в реальном коде лучше использовать strconv.Itoa, но тут упростим)
func itoa(i int) string {
	digits := "0123456789"
	if i == 0 {
		return "0"
	}
	negative := false
	if i < 0 {
		i = -i
		negative = true
	}
	var buf [12]byte
	bp := len(buf)
	for i > 0 {
		bp--
		buf[bp] = digits[i%10]
		i /= 10
	}
	if negative {
		bp--
		buf[bp] = '-'
	}
	return string(buf[bp:])
}