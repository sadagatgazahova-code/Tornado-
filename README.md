# MagFlow — Rust BitTorrent/Magnet Engine + High-Speed iOS Client

Полная реализация протокола BitTorrent & Magnet на Rust + быстрый HTTP/WebSocket transfer-сервер + нативное приложение для iOS (SwiftUI), сохраняющее файлы напрямую в общую папку **«Файлы» (На моём iPhone → MagFlow)**.

## Архитектура

```
iPhone (MagFlow SwiftUI)
  │  1. Вставляешь Magnet-ссылку или .torrent
  ▼  POST /api/torrents/magnet (Bearer Token + Live WebSocket /ws/events)
Rust Server (magflow-server)
  ├─ BEP 3  Bencode + Peer Wire Protocol + SHA-1 проверка каждой части
  ├─ BEP 5  Mainline Kademlia DHT (UDP KRPC: ping/find_node/get_peers/announce_peer)
  ├─ BEP 6  Fast Extension (HaveAll / HaveNone / RejectRequest / AllowedFast)
  ├─ BEP 9  Magnet URI + ut_metadata (скачивание метаданных прямо с пиров)
  ├─ BEP 10 Extension Protocol
  ├─ BEP 11 Peer Exchange (ut_pex IPv4/IPv6)
  ├─ BEP 15 UDP Tracker + BEP 23 HTTP/HTTPS Compact Tracker
  ├─ BEP 53 Выборочная загрузка файлов (`so=...`)
  └─ Scheduler: Rarest-First + Sequential + Endgame + 24x pipelined 16 KiB blocks
  │
  │  2. Сервер мгновенно отдаёт файл по HTTP Range (206 Partial Content) / streaming ZIP
  ▼  4-поточная Турбо-загрузка или фоновая URLSessionDownloadTask
iPhone → Файлы (На моём iPhone → MagFlow)
  (UIFileSharingEnabled=YES + LSSupportsOpeningDocumentsInPlace=YES)
```

## 1. Запуск Rust-сервера (терминал)

```bash
cd rust-torrent-server
cargo build --release

# Запуск сервера (с защитным токеном для iPhone)
./target/release/magflow-server serve \
  --bind 0.0.0.0:8080 \
  --download-dir ./downloads \
  --bt-port 6881 \
  --token "my-secret-token"
```

Или через Docker:
```bash
MAGFLOW_TOKEN="my-secret-token" docker compose up -d --build
```

### Терминальные CLI-команды Rust-движка
```bash
# Скачать magnet напрямую из терминала
magflow-server download "magnet:?xt=urn:btih:..." --output ./downloads --sequential

# Разобрать magnet-ссылку в JSON
magflow-server inspect-magnet "magnet:?xt=urn:btih:..."

# Проверить .torrent файл
magflow-server inspect-torrent ./file.torrent

# Запустить все юнит- и интеграционные тесты протокола
cargo test
```

## 2. Сборка iOS-приложения (macOS + Xcode)

```bash
cd ios-app/MagFlow
brew install xcodegen   # если не установлен
xcodegen generate
open MagFlow.xcodeproj
```

1. Выберите свою команду подписи (**Signing & Capabilities → Team**) и ваш iPhone.
2. Запустите на устройстве (`Cmd + R`).
3. Откройте вкладку **«Сервер»**, укажите адрес сервера (`http://<IP-сервера>:8080` или `https://ваш-домен`) и токен.
4. Вставьте любую `magnet:`-ссылку — сервер быстро скачает торрент, а iPhone автоматически заберёт файл напрямую в **Файлы → На моём iPhone → MagFlow** (в общих файлах).
