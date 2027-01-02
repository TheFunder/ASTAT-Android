# ASTAT `7.0.1` для Android

<p align="center">
  <strong>Оптический Relay-клиент «Prism» для Android с интерфейсом Liquid Glass 2.0 (AGSL) и нативным ядром Citrus</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-7.0.1%20Prism-38BDF8?style=flat-square" alt="Version 7.0.1 Prism" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-34D399?style=flat-square" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin%20%2B%20Compose-AGSL%20%2B%20R8-2563EB?style=flat-square" alt="Kotlin Compose AGSL" />
  <img src="https://img.shields.io/badge/License-MIT-64748B?style=flat-square" alt="MIT License" />
</p>

---

**ASTAT для Android** — мобильный клиент в едином оптическом стиле с [десктопной версией ASTAT](https://github.com/TheFunder/ASTAT), построенный на ядре **Citrus (`citrus-core` JNI + `sing-tun`)** и аппаратном интерфейсе **Jetpack Compose + AGSL**.

> [!IMPORTANT]
> Релиз **`7.0.1` («Prism» Hotfix)** исправляет непрерывность QS-плитки и Always-On VPN при обновлении с `6.3.1`, устраняет утечку FD в `TurnBridgeManager`, изолирует `PulseEngine` / `LeakAudit` через локальный прокси туннеля, включает сжатие нативных библиотек (`useLegacyPackaging = true`, резкое уменьшение размера APK) и улучшает энергопотребление (`versionCode = 70100..70103` по ABI). `applicationId = "com.remontyash.relay"` сохранён для бесшовного обновления без потери данных.

---

## Что нового в `v7.0.1` «Prism» (Hotfix)

- **Совместимость QS-плитки и Always-On VPN с `v6.3.1`:** восстановлены стаб-классы `com.remontyash.relay.vpn.RelayTileService` (единственный `QS_TILE` в манифесте — без дублей), `com.remontyash.relay.vpn.RelayVpnService` и `<activity-alias>` для `com.remontyash.relay.MainActivity`. На Android 13+ добавлена кнопка **«Добавить плитку в шторку»** в настройках.
- **Уменьшение размера APK:** включён `jniLibs { useLegacyPackaging = true }` и флаг `-Wl,-z,max-page-size=16384` в `scripts/build-citrus-webrtc.ps1`.
- **Безопасность и точность:** `PulseEngine` и `LeakAudit` идут через активный loopback-прокси туннеля (без прямых UDP STUN / TCP утечек ISP IP), исправлена утечка FD и блокировка `nativeNotifyNetworkChange()` в `TurnBridgeManager`.
- **Стабильность и батарея:** пауза фоновой телеметрии при выключенном экране, атомарная запись `config.yaml` под `FILE_LOCK`, защита `connectSelected()` от рестарта активного туннеля, подтверждение загрузки обновлений на мобильной сети + кнопка **«Отмена»** + без `startActivity` на IO-потоке, лимит `HealthProbePool` до `4–6` соединений, честный `nameserver-policy` и `MTU = 1280` для Aetheria/WebRTC внутри `AUTO`.

## Предыдущий релиз `v7.0.0` «Prism»

- **Балансировщик `AUTO` по умолчанию и 5 целей (`AutoGoal`):** `Быстрый`, `Стабильный`, `Игры`, `Стриминг`, `Баланс` (`url-test` / `fallback` / `load-balance`, `unified-delay: true`, `lazy: false` при активном VPN; `vkturn` изолирован).
- **Умный автотест (`HealthProbePool`):** до 8 воркеров с `1.5с` silent-release при отсутствии живых серверов, явные состояния `NodeHealth` (`Untested`, `Testing`, `Alive`, `Cached`, `Dead`), сводка «X / Y живых · Z не отвечают · W тест…», прогресс-бар, фильтры `Все` / `Живые` / `Скрыть мёртвые`, 4-полосный индикатор и блокировка порядка `_pinned`.
- **Главная и паритет UX:** строка `Авто (Быстрый) → <flag> <node> · <ms>`, чипы целей, кнопка спасения **«Перейти на Авто»**, опциональный **Exit IP / Country** (через туннель, IP маскирован) и предупреждения о квоте подписок.
- **Паритет настроек и безопасности:** удалён `global-client-fingerprint`, удалён неиспользуемый `SmartRouter.kt`, добавлен **фиксированный `mixed-port` + `Allow LAN`** (отклоняется без CSPRNG-пароля), **`fragment-opts` и `SingMux`** (выключены по умолчанию, авто-пропуск на HY2/WebRTC), импорт **`awg://` и AmneziaWG `.conf`**, опциональный **`transfer_check` (только Wi-Fi / `NET_CAPABILITY_NOT_METERED`)**.
- **Честный Android Kill Switch:** живой статус `Always-On` / `Lockdown` ОС, переход в настройки VPN в 1 тап и опциональный внутриприложенческий fail-closed guard.

## Предыдущий релиз `v6.3.1`

- **Надёжная активация прокси подписок внутри туннеля:** `activeLocalProxy` устанавливается только при успешной записи `mixed-port` в `config.yaml` (иначе логируется предупреждение и выполняется безопасный сброс в `null`).

## Изменения `v6.3.0`

- **Обновление подписок через активный VPN-туннель:** при подключённом VPN ядро Citrus поднимает локальный аутентифицированный `mixed-port` на `127.0.0.1` (`allow-lan: false`, случайный пароль на сессию), через который проходят обновления подписок без локальных DNS-утечек и с сохранением кэша при ошибках.
- **Автообновление подписок:** включено по умолчанию (можно отключить в `Настройки → Сеть`), учитывает `profile-update-interval` (`1–24` ч, по умолчанию `6` ч), проверяется при открытии приложения и каждые 30 минут в активном состоянии.
- **Чистый Liquid Glass 2.0 без `RGB-ленты внутри`:** облегчённый и более быстрый AGSL-шейдер (обратная совместимость старых JSON сохранена).
- **Плавная смена 3D-фигур фона:** двухфазное растворение (~460 мс) со сменой фигуры в невидимой точке — на GPU по-прежнему рендерится ровно одна фигура за кадр.
- **Дружелюбный загрузочный экран `astat^core`:** мгновенный показ реальных этапов загрузки без искусственных задержек.
- **Прозрачная безопасность TLS:** при включённой защите `skip-cert-verify: false` принудительно применяется ко всем протоколам, `rawProxyConfigJson` и `extraParamsJson`, а проблемные узлы помечаются бейджем **`TLS !`**.
- **Закрыты хвосты `v6.2.4`:** атомарная регистрация `activeSubJobs` через `CoroutineStart.LAZY`, отмена конфликтующих одиночных обновлений в `refreshAllSubscriptions()`, обнуление хвоста буфера `QrCodeDecoder` на усечённых строках YUV.

---

## Основные возможности

- **Liquid Glass 2.0 (Android 13+ / API 33+):** рифлёное стекло карточек (`FLUTED_GLASS_AGSL`), кристаллические переключатели и орб (`CRYSTAL_LENS_AGSL`), 8 3D-скульптур фона (`BACKDROP_SCULPTURE_V2_AGSL`) и палитра «Астат Obsidian» + 12 классических палитр. Автоматическая деградация на Android 8–12 / слабых GPU / Battery Saver.
- **Протоколы:** `VLESS` (`REALITY`, `XHTTP`, `Vision`, `gRPC`, `WS`), `Hysteria 2` (`obfs=gecko`, `salamander`, `webrtc`), `Trojan`, `Shadowsocks`, `TUIC v5`, `WireGuard` (`VK · TURN`, `WB · TURN`), `AnyTLS`, `SOCKS5`, `HTTP`.
- **Маршрутизация:** компактные бинарные правила **`.mrs`**, режимы «Без РФ», «Список» (только заблокированное), «Global» и «Только РФ», Split-Tunneling по приложениям.
- **Безопасность:** fail-closed хранилище (Android Keystore), строгая SSRF-защита для подписок и DoH, запрет cleartext HTTP по умолчанию, шифрование бэкапов (`PBKDF2-HMAC-SHA256` + `AES-256-GCM` + AAD), `LogSanitizer`, офлайн-сканер QR (ZXing), **ASTAT Pulse** и проверка утечек.
- **R8 и оптимизация:** `isMinifyEnabled = true`, `isShrinkResources = true`, `0.5×` downscale для размытых слоёв фона.

---

## Установка

Скачайте подходящий APK со страницы [Releases](https://github.com/TheFunder/ASTAT-Android/releases/latest) и установите поверх текущей версии:

| Файл | Архитектура | `versionCode` |
|---|---|---:|
| `ASTAT-7.0.1-arm64-v8a-release.apk` | Современные смартфоны (ARM64) | `70103` |
| `ASTAT-7.0.1-x86_64-release.apk` | Эмуляторы / x86_64 | `70102` |
| `ASTAT-7.0.1-armeabi-v7a-release.apk` | Старые устройства (ARMv7) | `70101` |
| `ASTAT-7.0.1-universal-release.apk` | Универсальный APK | `70100` |

---

## Сборка из исходников

Требования: **JDK 17**, **Android SDK** (`compileSdk 36`, `targetSdk 35`, `minSdk 26`).

```powershell
# 1. Загрузить нативные библиотеки ядра Citrus и базы GeoIP/GeoSite (если ещё не загружены)
powershell -ExecutionPolicy Bypass -File .\scripts\fetch-assets.ps1

# 2. Юнит-тесты и подписанные релизные APK (R8 + shrinkResources)
.\gradlew.bat testDebugUnitTest assembleRelease --no-daemon
```

---

## Лицензия

[MIT](LICENSE) © TheFunder
