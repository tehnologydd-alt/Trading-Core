# Trading Core v0.11.0 — фоновое наблюдение, уведомления и резервное копирование

Мониторинг всех избранных активов из одного foreground service dataSync, независимого от Activity; старт из открытого приложения, остановка из интерфейса/уведомления, START_STICKY при разрешённом системой восстановлении. Android 15+ ограничивает dataSync 6 часами фоновой работы за 24 часа, принудительное завершение/перезагрузка требуют пользовательского запуска. Никаких обходов ограничений ОС. При разрыве — отдельный актив, неподтверждённые прогнозы исключены из фильтра, виртуальные позиции разрешаются по новой наблюдаемой цене. Проверка непрерывности aggregate trade ID. События в SQLite v7 записываются триггерами в одной транзакции с прогнозом/позицией, скрытые контрольные прогнозы не уведомляются. Системные каналы Forecast / Virtual; уведомления старше 15 минут и отключённые каналы не публикуются. Нажатие открывает конкретную карточку. Экспорт ZIP через системный выбор файла: SQLite snapshot, проверка quick_check, SHA-256 и избранное; импорт пока не реализован. CI компилирует инструментальные тесты и запускает отдельное задание на Android 35 (SQLite, миграция, журнал уведомлений, восстановление, backup); фактический результат CI и проверка телефона ещё необходимы. DEMO/LIVE не изменены.

# Trading Core v0.10.0 — избранное, виртуальные счета и плечо

До 3 USDT perpetual активов из каталога Binance. Независимый поток каждого актива и общий синхронизированный трекер. Нельзя убрать актив с незавершённым прогнозом/позицией. Избранное сохраняется. SQLite v6: новый виртуальный счёт с произвольным стартом 0,01–1 000 000 USDT (только без открытых и неопределённых позиций; старые записи сохраняются, доступна сводка архива); пополнение отдельно от P&L; новые счета отключают автовход, фильтр не сбрасывается. Плечо 1–20, лимит маржи вместо лимита номинала, риск и доступная маржа ограничивают размер; плечо фиксируется для позиции. Упрощённый порог ликвидации по наблюдаемой цене (0,5% поддерживающей маржи + комиссия), не модель Binance; без funding, mark price, tier brackets и точного проскальзывания. Статистика торговли текущего счёта, прогнозы/фильтр общие. График закрытого P&L исключает пополнения; при пополнениях процент доходности не выводится. Фон, DEMO/LIVE ещё не реализованы. Требуется CI и тест миграции на устройстве.

# Trading Core Android — v0.9.0 (этап 9)

Модернизация UI: тёмная тема, четыре вкладки, график последних 60 закрытых M1-свечей Binance, индикаторы стакана и сделок, компактный виртуальный счёт, фильтры списка прогнозов, схема уровней TP/SL (не исторический график), прогресс целей, открытые позиции отдельно от истории, вкладки настроек и наглядная статистика. Формулы, SQLite и торговое исполнение не изменены. Только BTCUSDT/M1, Virtual, поток при открытом приложении. Данные графика берутся из фактического потока; пустое состояние не заполняется синтетическими данными. Android CI v0.8.0 прошёл, новая версия требует проверки сборки и устройства.

## Предыдущая документация

# Trading Core Android — v0.5.0 (этап 5)

Фильтр эффективности: настройки сохраняются в SQLite v3; миграции 1→3 и 2→3 без удаления истории. Доступна отдельная блокировка группы, сброс серии без удаления результатов, причина блокировки и скрытый виртуальный контроль. Настройки применяются к новым прогнозам, состояние пересчитывается по журналу после последнего сброса. Опубликованные прогнозы сохраняют исходный маршрут. Выключение автоматического фильтра пропускает новые сигналы, кроме отключённых вручную; при повторном включении используется пересчитанное состояние. Ручное отключение сохраняется при автоматическом восстановлении. Никакого ИИ, обучения или изменения торговых формул.

CI: Git checkout использует формат SHA-1 или SHA-256 по длине хеша и проверяет точное совпадение коммита. Локальные JVM-тесты проходят; Android-сборка и работа на устройстве требуют проверки. Только BTCUSDT/M1; виртуальные результаты прогнозов, не реальные сделки.

## Предыдущий этап

# Trading Core Android — этап 2, версия 0.2.0

Отдельный проект, APEX и ORBIT не изменены. Математические формулы из этапа 1 сохранены (`STAGE1.md`). Нет ИИ, самообучения, исследовательской лаборатории, искусственных прогнозов или сетевого подключения.

## Состав
- `core`: Kotlin/JVM, исходное математическое ядро, фильтр, интерфейс транзакционного журнала, координатор регистрации и закрытия прогнозов.
- `app`: Kotlin/Jetpack Compose, 4 экрана и настройки, SQLiteOpenHelper с транзакциями, внешним ключом и уникальными идентификаторами. Состояние фильтра восстанавливается из журнала закрытий; маршрут фиксируется при регистрации прогноза. Состояния не подменяются при повторном закрытии. База не содержит фиктивных записей.
- `.github/workflows/android.yml`: сборка debug APK и lint, публикация artifact. Workflow подготовлен, но не запускался.

## Проверка
`bash run-tests.sh` запускает 7 исходных и 6 новых групп тестов через Kotlin CLI и JDK. Результат в `test-results.txt`. Новые тесты используют in-memory реализацию журнала, включая создание нового координатора с тем же журналом; это не тест реального SQLite или перезапуска Android. Проверка Android UI, manifest, SQLite на устройстве и сборка APK остаются открытыми.

## Сборка на ПК
Установить JDK 17, Android SDK Platform 35, Android Build Tools и Gradle 8.9. Открыть корень проекта в Android Studio; при необходимости указать SDK через local.properties. Из корня выполнить `gradle :app:assembleDebug :app:lintDebug`. APK при успешной сборке: `app/build/outputs/apk/debug/app-debug.apk`. Gradle wrapper не включен; можно создать командой `gradle wrapper --gradle-version 8.9` в установленном Gradle. Для CI скопировать весь проект, включая скрытую папку `.github`, в отдельный репозиторий. Исходники не загружены в GitHub, APK не создан.

Версии: AGP 8.7.2, Gradle 8.9, Kotlin 2.1.21, Compose BOM 2024.10.01, minSdk 26, target/compile SDK 35. Зафиксированы для воспроизводимости, не заявлены как новейшие. Ссылки: https://developer.android.com/build/releases/agp-8-7-0-release-notes и https://kotlinlang.org/docs/gradle-configure-project.html.

## Ограничения и следующие задачи
- Нет Android SDK/Gradle в проверочной среде. Android-код написан, но не скомпилирован. Не считать эту версию готовым приложением.
- UI — функциональный каркас навигации и чтения агрегированных счетчиков, не окончательный дизайн. Настройки фильтра отображаются, но пока не редактируются. Ручной сброс фильтра из этапа 1 еще не интегрирован в SQLite. Пороговые настройки фиксированы.
- Журнал использует воспроизведение всех результатов по ключу; перед масштабированием нужен атомарный checkpoint с сохранением уникальности исходных событий. События закрытия по ключу должны поступать по времени; поздние события требуют обработки в будущем адаптере исполнения. Идентичность прогноза и результата проверяется; идентификатор следует расширить для нескольких бирж при интеграции.
- Нет подключения к бирже, реальных данных, генерации рабочего потока, контроля TP/SL и виртуального исполнения. Демо/Live не реализованы; ключи не хранятся. Нет фонового сервиса или резервного копирования.
- Следующий этап: Binance USD-M futures public REST/WS, локальная синхронизация стакана, агрессивные сделки, закрытые свечи, контроль свежести и разрывов, ограничение памяти. Подключить реальные данные к математическому ядру без изменения формул.

## v0.3.0 — live public feed (stage 3)
- Binance USD-M only, BTCUSDT / M1 initially, foreground only. Separate public depth and market aggregate trade/kline routes. No private endpoints or API keys.
- REST snapshot buffered against diff depth; U/u bridge and pu continuity; invalid/crossed book or stream failure reconnects. Top 20 levels on each side, notional-weighted; 30-second rolling aggressive trade window, 5-second freshness and 2-second cross-stream skew.
- REST candle history and closed WebSocket candles; candidates are evaluated but not yet published/settled (stage 4).
- JVM tests via `bash run-tests.sh`; Android build/runtime and public network not verified locally. No real/demo trading, no background operation yet.
- Official docs: https://developers.binance.com/en/docs/products/derivatives-trading-usds-futures/websocket-market-streams/Connect and https://developers.binance.com/en/docs/products/derivatives-trading-usds-futures/websocket-market-streams/How-to-manage-a-local-order-book-correctly

## v0.4.0 — forecast lifecycle (stage 4)
- The foreground Binance BTCUSDT/M1 feed registers eligible candidates in the durable journal. Forecast identity is unchanged, with one open forecast per signal key. Blocked keys are routed to shadow tracking and excluded from the public cards.
- A forecast waits for a subsequent observed market trade at the reference entry or better, expires after 15 minutes without entry, or cancels if invalidated before entry. Active forecasts track TP1–TP3 and SL from each sequential aggregate trade, not the throttled UI refresh. TP exits assume equal thirds at target prices; stop uses observed price. Model cost is 0.05% per side (not a verified account fee); no exchange fills, funding or order-book execution simulation. These are hypothetical forecast outcomes, not trading P&L.
- A disconnection, app stop or process restart marks pending/active observations UNVERIFIED without recording a filter outcome. Missing path is not inferred from a candle or fabricated. SQLite schema v2 adds a tracking table non-destructively. Tracking and completed net-R filter events are saved within the same transaction. Public cards show open forecasts and history (latest 100 working records); shadow records stay private to the filter.
- Kotlin CLI tests include lifecycle, fees, short, partial targets, expiry, gap handling, routing and deduplication. Android compilation, SQLite on device and live Binance integration remain unverified. Demo/live exchange execution is not implemented. CI runner pinned to Ubuntu 24.04 and checkout uses the triggering ref rather than an unreachable commit in the previous run.

## v0.6.0 — виртуальный торговый счёт

Локальная симуляция: начальный баланс 1000 USDT, номинал позиции 100 USDT, без плеча в модели резервирования, комиссия 0,05% на сторону. По умолчанию виртуальные входы включены; выключатель прекращает новые входы, но не сопровождение уже открытых. Только рабочие прогнозы и только в момент наблюдаемого входа; одна незавершённая позиция на актив. Три равные части, цены целей модельные, стоп по наблюдаемой сделке. Баланс включает реализованный результат и комиссии, не является equity. Проскальзывание, funding, биржевые ограничения размера, маржинальные требования и ликвидации не моделируются. При потере данных остаток помечается UNVERIFIED и резервируется; новые входы блокируются до реализации процедуры разрешения разрыва (этап 7). Старые прогнозы не превращаются в позиции задним числом. Демо и Live отсутствуют. SQLite v4, миграция без удаления существующих данных. Android CI и работа на устройстве требуют проверки.

## Этап 7 — v0.7.0
- Исправлена регистрация Gradle verifyCore: JavaExec регистрируются вне конфигурации агрегирующей задачи. Тесты не отключены.
- SQLite v5: сохранение риск-политики и причин закрытия виртуальных позиций. Миграция сохраняет прежние данные; старые позиции не получают новый BE автоматически.
- Размер новой виртуальной позиции ограничен номиналом, балансом/резервом, расчётным риском до SL с комиссиями; лимит одновременно открытых позиций и чистого закрытого убытка за текущий день UTC. Это не гарантированный предел убытка при скачке цены.
- После TP1 опциональный стоп безубытка для оставшегося объёма с учётом комиссии; выход по наблюдаемой цене. Прогноз сопровождается независимо, его исходные уровни и результат фильтра не меняются.
- При пропуске событий остаток виртуальной позиции закрывается на первой подходящей наблюдаемой сделке после синхронизации потока, с причиной GAP_RECOVERY. Не реконструируются пропущенные TP/SL. Непроверенный прогноз не участвует в фильтре.
- DEMO/LIVE по-прежнему недоступны. Начальные параметры: максимум 100 USDT, риск 1%, дневной закрытый убыток 30 USDT, до 3 позиций, BE после TP1. Все пороги предварительные, изменяемые в настройках.
- Android CI и физическое устройство требуют отдельного подтверждения.


## Этап 8 · 0.8.0
Статистика закрытых виртуальных сделок за весь период, отдельно от рабочих и контрольных прогнозов. Чистый P&L, комиссии, win rate, profit factor, просадка по закрытиям, доходность от стартового баланса, последние 100 точек баланса, раздельные методики и версии. История сделок по 50 записей, обновление вручную. Нет новых таблиц, миграций и изменения формул. Начальный баланс остаётся фиксированным. График не является mark-to-market equity.
