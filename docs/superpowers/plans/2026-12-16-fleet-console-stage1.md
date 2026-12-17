# Панель управления парком шлюзов — Этап 1: фундамент

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

> **Состояние на 17.12.2026.** Задачи 0–18 выполнены и отревьюены по отдельности. Два сквозных финальных ревью вернули **FAIL**: 3 Important в приложении и 8 Important в панели, все — точечные, без переделки архитектуры. Требования к правкам закреплены отдельным документом: `docs/superpowers/plans/2026-12-17-fleet-console-stage1-final-fixes.md`. Этот план остаётся источником истины для того, что уже построено; правки по финальному ревью — в новом документе.

**Goal:** Агент телеметрии в приложении «Device Tools» плюс веб-панель на VPS: карточки всех линий, роли с гранулярными правами, вход через Telegram, журнал звонков, SMS, USSD для админа, журнал действий.

**Architecture:** Телефон сам выходит на панель по HTTPS (никаких входящих соединений к телефону) и держит один канал: телеметрия уходит POST-ом, команды приходят long-poll-ом, поток аудио/кадров — отдельной длинной загрузкой. Панель — FastAPI + SQLite + Jinja/HTMX, SSE для живых обновлений. Права проверяются на сервере перед каждой командой.

**Tech Stack:** Приложение — Kotlin, minSdk 24, compile/target 35, JDK 17, Gradle 8.9, AGP 8.7.3, JUnit 4, **без новых рантайм-зависимостей** (в test-скоупе — одна: `org.json`, см. Task 0). Панель — Python 3.12, FastAPI, uvicorn, sqlite3 (WAL), Jinja2, HTMX, itsdangerous, python-multipart (нужен Starlette для разбора форм, см. Task 10), pytest + httpx.

## Global Constraints

- Спецификация: `docs/superpowers/specs/2026-12-16-fleet-console-design.md`. Расхождение с ней — повод остановиться и спросить, а не додумывать.
- **Приложение: ни одной новой рантайм-зависимости.** Ни OkHttp, ни WebSocket-клиента, ни библиотеки µ-law. Только то, что уже есть в проекте: `HttpsURLConnection` (как в `update/UpdateChecker.kt`), `SipTrust`/`SipTrustProvider` (свой CA), `PcmuCodec` (µ-law). Единственное исключение — `testImplementation("org.json:json:…")`: это test-скоуп, в APK она не попадает (см. Task 0).
- **Агент не имеет права сломать шлюз.** Отдельный поток, свои таймауты, никаких общих блокировок с аудиопутём и SIP-клиентом. Агент не стартует, пока не задан адрес сервера. Исключение внутри агента не должно рвать SIP-регистрацию — это проверяется тестом.
- TDD: сначала падающий тест, потом реализация. Тест обязан падать по нужной причине (см. ожидаемый вывод в шаге).
- Коммиты в приложении подписываются `GenaLC <genadiyromanov02@gmail.com>`. Имя пользователя не появляется в коммитах, метаданных и артефактах.
- Приложение — English UI (как сейчас). Панель — **русский UI**: её пользователи администратор и агенты.
- Панель: секреты только в `.env` на VPS, никогда в репозитории. Репозиторий панели — отдельный: `GenaLC/fleet-console`.
- Панель не трогает FreePBX и диалпланы: всё, что она делает с линией, идёт через агента в приложении.
- Пути: приложение — `~/Desktop/Minimax/gsm2sip` (ветка `feature/cubot-gsm-gateway`); панель — `~/Desktop/Minimax/fleet-console`.

### Что проверено заранее

План прошёл самопроверку — эти дефекты найдены и исправлены **до** начала работы:

| Что | Как проверено |
|---|---|
| `org.json` в unit-тестах — заглушка из `android.jar` | пробный тест `JsonProbeTest`: без зависимости падает с `AssertionError`, с `testImplementation("org.json:json:20231013")` — зелёный (Task 0) |
| `FleetAgent` без `Context` (через `TelemetrySource`) | агент тестируется на JVM: фейковые `TelemetrySource` и `FleetHost` (Task 8) |
| `JSONObject.quote` вместо самописных «кавычек» | `JSONObject.quote` — статический метод `org.json`, доступен с API 1 (Task 8) |
| два `companion object` в одном классе — не компилируется | объединены в один (Task 8) |
| `running` был производным от живого потока — тест не мог стать зелёным | `running` — флаг `started` (Task 8) |
| `app/main.py` не поднимался: нет `Path`, роутеры и папки `static` ещё нет | `create_app` без роутеров, `app/static/.gitkeep`, `--factory` при запуске (Task 9) |
| `conftest.py` импортировал `app.auth` до его появления — ломал все тесты | импорт `serializer` перенесён внутрь функции (Task 9) |
| `link_identity` делал `UPDATE` по несуществующей строке | заменён на `INSERT ... ON CONFLICT DO UPDATE` (Task 10) |
| `make_client(tmp_path, monkeypatch)` вызывался без `monkeypatch` | подпись приведена в соответствие (Task 12) |
| `args` приходили объектом, а читались строкой | `obj.optJSONObject("args")` (Task 8) |
| `decodeChunks` не отличал «ждём данных» от «поток рассинхронизирован» и не говорил, сколько байт прочитано — потерянный байт навсегда останавливал разбор | по решению заказчика: `DecodeResult(chunks, consumed, error)` + тесты на стороне декодера (Task 1) |

---

### Task 0: Настоящий JSON в unit-тестах

**Files:**
- Modify: `app/build.gradle.kts`
- Test: `app/src/test/java/com/callagent/gateway/fleet/JsonProbeTest.kt`

**Зачем:**
`org.json` из `android.jar` — заглушка. В JVM-тестах (`unitTests.isReturnDefaultValues = true`)
`JSONObject.put()` возвращает `null`, и любой тест, который строит или разбирает JSON,
падает. Задачи 2, 4 и 8 проверяют JSON в тестах, поэтому сначала нужен настоящий
`org.json` в test-скоупе.

**Что это не ломает:** зависимость объявлена как `testImplementation` — в рантайм-классpath
приложения она не входит и в APK не попадает. В самом приложении `org.json` остаётся
системным, как сейчас (`CallLogStore`, `SmsStore`, `UpdateChecker`).

- [ ] **Step 1: Добавить зависимость**

В `app/build.gradle.kts`, в блок `dependencies`:

```kotlin
    testImplementation("org.json:json:20231013")
```

- [ ] **Step 2: Проверить пробным тестом**

`app/src/test/java/com/callagent/gateway/fleet/JsonProbeTest.kt`:

```kotlin
package com.callagent.gateway.fleet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class JsonProbeTest {

    @Test
    fun `org json works in unit tests`() {
        val obj = JSONObject()
        obj.put("v", "hello \"world\"")
        assertEquals("{\"v\":\"hello \\\"world\\\"\"}", obj.toString())
    }
}
```

Run: `./gradlew testDebugUnitTest --tests '*JsonProbeTest*' --no-daemon`
Expected: BUILD SUCCESSFUL — 1 тест зелёный.

**Проверено заранее на этой машине:** без зависимости тот же тест падает
(`java.lang.AssertionError` в `JsonProbeTest.kt:13`), с зависимостью — зелёный.

- [ ] **Step 3: Закоммитить**

```bash
git add app/build.gradle.kts app/src/test/java/com/callagent/gateway/fleet/JsonProbeTest.kt
git commit -m "test(fleet): настоящий org.json в unit-тестах"
```

---

### Task 1: Протокол потока в приложении

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/FleetProtocol.kt`
- Test: `app/src/test/java/com/callagent/gateway/fleet/FleetProtocolTest.kt`

**Interfaces:**
- Produces: `FleetProtocol.encodeChunk(type: Int, payload: ByteArray): ByteArray`, `FleetProtocol.decodeChunks(buffer: ByteArray): FleetProtocol.DecodeResult`, `FleetProtocol.DecodeResult(chunks: List<Chunk>, consumed: Int, error: String?)`, `FleetProtocol.Chunk(type: Int, payload: ByteArray)`, константы `CHUNK_AUDIO = 1`, `CHUNK_FRAME = 2`, `MAX_PAYLOAD = 1 shl 20`.

  `DecodeResult.consumed` — сколько байт буфера разобрано; остаток читатель
  оставляет на следующий вызов. `DecodeResult.error` — `null`, пока поток цел;
  непустая строка означает, что длина в кадре невозможна, то есть поток
  рассинхронизирован и ждать следующих байтов бессмысленно.

- [ ] **Step 1: Написать падающий тест**

`app/src/test/java/com/callagent/gateway/fleet/FleetProtocolTest.kt`:

```kotlin
package com.callagent.gateway.fleet

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetProtocolTest {

    @Test
    fun `a chunk round-trips through the wire format`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val encoded = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, payload)
        val result = FleetProtocol.decodeChunks(encoded)
        assertEquals(1, result.chunks.size)
        assertEquals(FleetProtocol.CHUNK_AUDIO, result.chunks[0].type)
        assertArrayEquals(payload, result.chunks[0].payload)
        assertNull(result.error)
    }

    @Test
    fun `several chunks in one buffer are all decoded`() {
        val buffer = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_FRAME, byteArrayOf(9)) +
            FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, byteArrayOf(8, 7))
        val result = FleetProtocol.decodeChunks(buffer)
        assertEquals(2, result.chunks.size)
        assertEquals(FleetProtocol.CHUNK_FRAME, result.chunks[0].type)
        assertEquals(FleetProtocol.CHUNK_AUDIO, result.chunks[1].type)
        assertEquals(buffer.size, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `an incomplete chunk is not decoded`() {
        val full = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, ByteArray(10) { 1 })
        val result = FleetProtocol.decodeChunks(full.copyOf(full.size - 3))
        assertTrue(result.chunks.isEmpty())
        assertEquals(0, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `a payload longer than the limit is refused`() {
        val tooBig = ByteArray(FleetProtocol.MAX_PAYLOAD + 1)
        assertTrue(FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, tooBig).isEmpty())
    }

    @Test
    fun `the decoder says how many bytes it took`() {
        val first = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, byteArrayOf(1, 2))
        val second = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_FRAME, byteArrayOf(3))
        val result = FleetProtocol.decodeChunks(first + second)
        assertEquals(2, result.chunks.size)
        assertEquals(first.size + second.size, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `a trailing partial chunk is left for the next read`() {
        val whole = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, byteArrayOf(1, 2, 3))
        val result = FleetProtocol.decodeChunks(whole + byteArrayOf(9, 9))
        assertEquals(1, result.chunks.size)
        assertEquals(whole.size, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `an impossible length is a protocol error and not a wait`() {
        // Type, then a length of 0x00200001 — one byte past the limit.
        val broken = byteArrayOf(1, 0, 0x20, 0, 1)
        val result = FleetProtocol.decodeChunks(broken)
        assertTrue(result.chunks.isEmpty())
        assertEquals(0, result.consumed)
        assertNotNull(result.error)
    }

    @Test
    fun `an empty buffer is nothing to decode and no error`() {
        val result = FleetProtocol.decodeChunks(ByteArray(0))
        assertTrue(result.chunks.isEmpty())
        assertEquals(0, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `a chunk may carry no payload at all`() {
        val result = FleetProtocol.decodeChunks(
            FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, ByteArray(0)))
        assertEquals(1, result.chunks.size)
        assertEquals(0, result.chunks[0].payload.size)
        assertEquals(5, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `the biggest allowed payload survives the round trip`() {
        val payload = ByteArray(FleetProtocol.MAX_PAYLOAD) { 7 }
        val result = FleetProtocol.decodeChunks(
            FleetProtocol.encodeChunk(FleetProtocol.CHUNK_FRAME, payload))
        assertEquals(1, result.chunks.size)
        assertEquals(FleetProtocol.MAX_PAYLOAD, result.chunks[0].payload.size)
        assertNull(result.error)
    }
}
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*FleetProtocolTest*' --no-daemon`
Expected: FAILED — компиляция, `Unresolved reference: FleetProtocol`.

- [ ] **Step 3: Реализовать формат**

`app/src/main/java/com/callagent/gateway/fleet/FleetProtocol.kt`:

```kotlin
package com.callagent.gateway.fleet

/**
 * The binary framing of the stream channel.
 *
 * A chunk is one byte of type, four bytes of length (big-endian) and the
 * payload.  The same framing carries the audio frames and the screen
 * captures, so a reader never has to know which is which beyond the type.
 */
object FleetProtocol {

    /** Audio: µ-law, 8 kHz, mono, 20 ms per chunk. */
    const val CHUNK_AUDIO = 1

    /** A screen capture: JPEG. */
    const val CHUNK_FRAME = 2

    /** Nothing bigger than a JPEG frame may be declared. */
    const val MAX_PAYLOAD = 1 shl 20

    data class Chunk(val type: Int, val payload: ByteArray)

    /**
     * What one decoding pass found.
     *
     * [consumed] is how many bytes were taken from the buffer: the caller
     * keeps the remainder for the next read.  [error] is null while the
     * stream is healthy.  A broken length means the stream is out of step —
     * the reader has to give up instead of waiting for bytes that will never
     * make sense.
     */
    data class DecodeResult(
        val chunks: List<Chunk>,
        val consumed: Int,
        val error: String? = null
    )

    /**
     * Frame one payload.  An empty array means the payload did not fit, which
     * is a programming error rather than a network condition: the caller must
     * not put more than [MAX_PAYLOAD] into a chunk.
     */
    fun encodeChunk(type: Int, payload: ByteArray): ByteArray {
        if (payload.size > MAX_PAYLOAD) return ByteArray(0)
        val out = ByteArray(5 + payload.size)
        out[0] = type.toByte()
        out[1] = (payload.size ushr 24).toByte()
        out[2] = (payload.size ushr 16).toByte()
        out[3] = (payload.size ushr 8).toByte()
        out[4] = payload.size.toByte()
        System.arraycopy(payload, 0, out, 5, payload.size)
        return out
    }

    /**
     * Decode every complete chunk in the buffer.  A trailing partial chunk is
     * left for the next read — a stream has no message boundaries — and
     * [DecodeResult.consumed] says where that remainder starts.
     */
    fun decodeChunks(buffer: ByteArray): DecodeResult {
        val out = mutableListOf<Chunk>()
        var offset = 0
        while (buffer.size - offset >= 5) {
            val type = buffer[offset].toInt() and 0xFF
            val length = ((buffer[offset + 1].toInt() and 0xFF) shl 24) or
                ((buffer[offset + 2].toInt() and 0xFF) shl 16) or
                ((buffer[offset + 3].toInt() and 0xFF) shl 8) or
                (buffer[offset + 4].toInt() and 0xFF)
            if (length < 0 || length > MAX_PAYLOAD) {
                return DecodeResult(out, offset, "impossible length $length")
            }
            if (buffer.size - offset - 5 < length) break
            out += Chunk(type, buffer.copyOfRange(offset + 5, offset + 5 + length))
            offset += 5 + length
        }
        return DecodeResult(out, offset, null)
    }
}
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `./gradlew testDebugUnitTest --tests '*FleetProtocolTest*' --no-daemon`
Expected: BUILD SUCCESSFUL, 10 тестов зелёные.

- [ ] **Step 5: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/FleetProtocol.kt \
        app/src/test/java/com/callagent/gateway/fleet/FleetProtocolTest.kt
git commit -m "feat(fleet): формат кадров потока удалённого доступа"
```

---

### Task 2: Модель телеметрии и шкала сигнала

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/FleetStatus.kt`
- Test: `app/src/test/java/com/callagent/gateway/fleet/FleetStatusTest.kt`

**Interfaces:**
- Produces: `SimStatus(slot, subscriptionId, carrierName, number, networkType, dbm, hasService)`, `FleetStatus(deviceId, deviceName, model, androidRelease, appVersion, batteryPercent, charging, sims, sipRegistered, bridgeState, onlineSinceMs, collectedAtMs)`, `FleetStatusJson.toJson(status): String`, `FleetStatusJson.signalLabel(dbm: Int?): String`.

- [ ] **Step 1: Написать падающий тест**

```kotlin
package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetStatusTest {

    @Test
    fun `no reading means no network`() {
        assertEquals("нет сети", FleetStatusJson.signalLabel(null))
    }

    @Test
    fun `signal strength is reported in words`() {
        assertEquals("слабо", FleetStatusJson.signalLabel(-110))
        assertEquals("средне", FleetStatusJson.signalLabel(-95))
        assertEquals("хорошо", FleetStatusJson.signalLabel(-70))
    }

    @Test
    fun `the boundaries belong to the stronger side`() {
        assertEquals("средне", FleetStatusJson.signalLabel(-100))
        assertEquals("средне", FleetStatusJson.signalLabel(-86))
        assertEquals("хорошо", FleetStatusJson.signalLabel(-85))
    }

    @Test
    fun `status carries every sim of the device`() {
        val status = FleetStatus(
            deviceId = "gw-abc", deviceName = "Bandit-1001", model = "Pixel 4a",
            androidRelease = "13", appVersion = "1.4.29", batteryPercent = 63,
            charging = false,
            sims = listOf(
                SimStatus(0, 3, "Beeline", "+79001234567", "LTE", -91, true),
                SimStatus(1, 4, "MTS", "", "нет сети", null, false)
            ),
            sipRegistered = true, bridgeState = "IDLE", onlineSinceMs = 1_700_000_000_000,
            collectedAtMs = 1_700_000_030_000
        )
        val json = FleetStatusJson.toJson(status)
        assertTrue(json.contains("\"carrier\":\"Beeline\""))
        assertTrue(json.contains("\"label\":\"средне\""))
        assertTrue(json.contains("\"label\":\"нет сети\""))
        assertTrue(json.contains("\"battery\":63"))
        assertTrue(json.contains("\"sip_registered\":true"))
    }
}
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*FleetStatusTest*' --no-daemon`
Expected: FAILED — `Unresolved reference: FleetStatusJson`.

- [ ] **Step 3: Реализовать модель**

`app/src/main/java/com/callagent/gateway/fleet/FleetStatus.kt`:

```kotlin
package com.callagent.gateway.fleet

import org.json.JSONArray
import org.json.JSONObject

/** What one SIM card of the device is doing right now. */
data class SimStatus(
    val slot: Int,
    val subscriptionId: Int,
    val carrierName: String,
    val number: String,
    val networkType: String,
    val dbm: Int?,
    val hasService: Boolean
)

/** Everything the panel shows on a device card. */
data class FleetStatus(
    val deviceId: String,
    val deviceName: String,
    val model: String,
    val androidRelease: String,
    val appVersion: String,
    val batteryPercent: Int,
    val charging: Boolean,
    val sims: List<SimStatus>,
    val sipRegistered: Boolean,
    val bridgeState: String,
    val onlineSinceMs: Long,
    val collectedAtMs: Long
)

/** The status as the panel reads it. */
object FleetStatusJson {

    /** Below this the signal is not usable for a call. */
    private const val WEAK_DBM = -100

    /** From here up the signal is good. */
    private const val GOOD_DBM = -85

    /** The word the card shows instead of a number. */
    fun signalLabel(dbm: Int?): String = when {
        dbm == null -> "нет сети"
        dbm < WEAK_DBM -> "слабо"
        dbm < GOOD_DBM -> "средне"
        else -> "хорошо"
    }

    fun toJson(s: FleetStatus): String {
        val sims = JSONArray()
        for (sim in s.sims) {
            sims.put(JSONObject().apply {
                put("slot", sim.slot)
                put("subscription_id", sim.subscriptionId)
                put("carrier", sim.carrierName)
                put("number", sim.number)
                put("network_type", sim.networkType)
                if (sim.dbm != null) put("dbm", sim.dbm) else put("dbm", JSONObject.NULL)
                put("label", signalLabel(sim.dbm))
                put("has_service", sim.hasService)
            })
        }
        return JSONObject().apply {
            put("device_id", s.deviceId)
            put("device_name", s.deviceName)
            put("model", s.model)
            put("android", s.androidRelease)
            put("app_version", s.appVersion)
            put("battery", s.batteryPercent)
            put("charging", s.charging)
            put("sims", sims)
            put("sip_registered", s.sipRegistered)
            put("bridge_state", s.bridgeState)
            put("online_since", s.onlineSinceMs)
            put("collected_at", s.collectedAtMs)
        }.toString()
    }
}
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `./gradlew testDebugUnitTest --tests '*FleetStatusTest*' --no-daemon`
Expected: BUILD SUCCESSFUL, 4 теста зелёные.

- [ ] **Step 5: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/FleetStatus.kt \
        app/src/test/java/com/callagent/gateway/fleet/FleetStatusTest.kt
git commit -m "feat(fleet): телеметрия линии и шкала уровня сигнала"
```

---

### Task 3: Конфигурация агента: адрес, код привязки, секрет

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/FleetConfig.kt`
- Test: `app/src/test/java/com/callagent/gateway/fleet/FleetConfigTest.kt`

**Interfaces:**
- Produces: `FleetConfig.normalizeServerUrl(raw: String): String?`, `FleetConfig.isValidPairingCode(code: String): Boolean`, `FleetConfig.newDeviceSecret(): String`.

Идентификатор линии (`device_id`) назначает **панель**: админ создаёт линию, панель
заводит для неё строку и выдаёт одноразовый код. Телефон по коду получает от панели
готовый `device_id` и сохраняет его. Телефон генерирует только **секрет** — он уходит
на панель один раз и хранится там в виде sha256.

Адрес панели решает, **куда уйдёт секрет устройства**, поэтому проверка строгая:
только схема http/https, только хост, без логина с паролем, без пути и без запроса.
`http://` остаётся допустимым — так поднимают панель в локальной сети, — и тогда
секрет идёт по сети открытым текстом.

- [ ] **Step 1: Написать падающий тест**

```kotlin
package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetConfigTest {

    @Test
    fun `a bare host becomes an https address`() {
        assertEquals("https://fleet.example.com", FleetConfig.normalizeServerUrl("fleet.example.com"))
    }

    @Test
    fun `a trailing slash is dropped`() {
        assertEquals("https://fleet.example.com", FleetConfig.normalizeServerUrl("https://fleet.example.com/"))
    }

    @Test
    fun `an http address is kept as it is`() {
        assertEquals("http://10.0.0.5:8080", FleetConfig.normalizeServerUrl(" http://10.0.0.5:8080 "))
    }

    @Test
    fun `nothing is not an address`() {
        assertNull(FleetConfig.normalizeServerUrl(""))
        assertNull(FleetConfig.normalizeServerUrl("   "))
        assertNull(FleetConfig.normalizeServerUrl("ftp://host"))
    }

    @Test
    fun `an address with credentials is refused`() {
        assertNull(FleetConfig.normalizeServerUrl("https://user:pass@fleet.example.com"))
    }

    @Test
    fun `an address that hides a foreign host is refused`() {
        assertNull(FleetConfig.normalizeServerUrl("fleet.example.com@evil.example.com"))
    }

    @Test
    fun `an address with a path is refused`() {
        assertNull(FleetConfig.normalizeServerUrl("https://fleet.example.com/api"))
    }

    @Test
    fun `an address that is not a host is refused`() {
        assertNull(FleetConfig.normalizeServerUrl("https://not a host"))
    }

    @Test
    fun `a pairing code is six digits`() {
        assertTrue(FleetConfig.isValidPairingCode("123456"))
        assertFalse(FleetConfig.isValidPairingCode("12345"))
        assertFalse(FleetConfig.isValidPairingCode("1234567"))
        assertFalse(FleetConfig.isValidPairingCode("12345a"))
    }

    @Test
    fun `a pairing code is made of ordinary digits only`() {
        assertFalse(FleetConfig.isValidPairingCode("١٢٣٤٥٦"))
        assertFalse(FleetConfig.isValidPairingCode("１２３４５６"))
    }

    @Test
    fun `the device secret is random and long enough`() {
        val secret = FleetConfig.newDeviceSecret()
        assertEquals(32, secret.length)
        assertTrue(secret.all { it in "0123456789abcdef" })
        assertFalse(secret == FleetConfig.newDeviceSecret())
    }
}
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*FleetConfigTest*' --no-daemon`
Expected: FAILED — `Unresolved reference: FleetConfig`.

- [ ] **Step 3: Реализовать**

```kotlin
package com.callagent.gateway.fleet

import java.net.URI
import java.security.SecureRandom

/**
 * How the device reaches the panel, and how the panel knows it is talking to
 * the device it thinks it is.
 *
 * The secret is generated here and never leaves the phone except over the
 * link to the panel: with an https address it travels over TLS, while an
 * explicit http address is kept for a panel on the local network — there the
 * secret travels in the clear.
 */
object FleetConfig {

    private val random = SecureRandom()

    /**
     * The panel's address.  A bare host means https, because the secret
     * crosses this link.
     *
     * The address decides where the secret is sent, so it has to name a host
     * and nothing else: credentials, a path or a query are refused.
     */
    fun normalizeServerUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val scheme = withScheme.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val rest = withScheme.substringAfter("://").trim('/')
        if (rest.isEmpty()) return null
        val uri = try {
            URI("$scheme://$rest")
        } catch (e: Exception) {
            return null
        }
        if (uri.userInfo != null) return null
        val host = uri.host ?: return null
        if (host.isEmpty()) return null
        if (uri.path.isNotEmpty() && uri.path != "/") return null
        if (uri.query != null || uri.fragment != null) return null
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "$scheme://$host$port"
    }

    /** The one-time code the administrator types into the phone. */
    fun isValidPairingCode(code: String): Boolean {
        val trimmed = code.trim()
        return trimmed.length == 6 && trimmed.all { it in '0'..'9' }
    }

    /** The device's own secret: 128 bits, hex. */
    fun newDeviceSecret(): String = randomHex(16)

    private fun randomHex(bytes: Int): String {
        val out = ByteArray(bytes)
        random.nextBytes(out)
        return out.joinToString("") { "%02x".format(it) }
    }
}
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `./gradlew testDebugUnitTest --tests '*FleetConfigTest*' --no-daemon`
Expected: BUILD SUCCESSFUL, 11 тестов зелёные.

- [ ] **Step 5: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/FleetConfig.kt \
        app/src/test/java/com/callagent/gateway/fleet/FleetConfigTest.kt
git commit -m "feat(fleet): адрес панели, код привязки и секрет устройства"
```

---

### Task 4: Разбор команд панели

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/CommandRouter.kt`
- Test: `app/src/test/java/com/callagent/gateway/fleet/CommandRouterTest.kt`

**Interfaces:**
- Produces: sealed class `FleetCommand` with `SendSms(to, text)`, `Ussd(code)`, `Journal(limit)`, `SmsHistory(limit)`, `CaptureFrame(width)`, `Tap(x, y)`, `Swipe(x1, y1, x2, y2, durationMs)`, `Key(code)`, `Text(text)`, `ListenStart`, `ListenStop`; sealed class `Parsed` with `Ok(command)` and `Err(reason)`; `CommandRouter.parse(name: String, argsJson: String): Parsed`.

- [ ] **Step 1: Написать падающий тест**

```kotlin
package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandRouterTest {

    @Test
    fun `an sms command is read`() {
        val parsed = CommandRouter.parse("send_sms", """{"to":"+79001234567","text":"привет"}""")
        assertTrue(parsed is Parsed.Ok)
        val cmd = (parsed as Parsed.Ok).command
        assertEquals(FleetCommand.SendSms("+79001234567", "привет"), cmd)
    }

    @Test
    fun `a ussd command needs a code`() {
        val parsed = CommandRouter.parse("ussd", """{"code":"*100#"}""")
        assertEquals(FleetCommand.Ussd("*100#"), (parsed as Parsed.Ok).command)
        assertTrue(CommandRouter.parse("ussd", "{}") is Parsed.Err)
    }

    @Test
    fun `an unknown command is refused with a reason`() {
        val parsed = CommandRouter.parse("reboot", "{}")
        assertTrue(parsed is Parsed.Err)
        assertTrue((parsed as Parsed.Err).reason.isNotEmpty())
    }

    @Test
    fun `malformed arguments are refused`() {
        assertTrue(CommandRouter.parse("send_sms", "not json") is Parsed.Err)
        assertTrue(CommandRouter.parse("tap", """{"x":"a","y":2}""") is Parsed.Err)
    }

    @Test
    fun `a tap outside the screen is refused`() {
        assertTrue(CommandRouter.parse("tap", """{"x":-1,"y":2}""") is Parsed.Err)
    }

    @Test
    fun `the listening commands take no arguments`() {
        assertEquals(FleetCommand.ListenStart, (CommandRouter.parse("listen_start", "{}") as Parsed.Ok).command)
        assertEquals(FleetCommand.ListenStop, (CommandRouter.parse("listen_stop", "{}") as Parsed.Ok).command)
    }

    @Test
    fun `a field that is not a string is refused`() {
        assertTrue(CommandRouter.parse("ussd", """{"code":123}""") is Parsed.Err)
        assertTrue(CommandRouter.parse("send_sms", """{"to":123,"text":"hi"}""") is Parsed.Err)
        assertTrue(CommandRouter.parse("text", """{"text":true}""") is Parsed.Err)
    }

    @Test
    fun `an explicit null is not a value`() {
        assertTrue(CommandRouter.parse("ussd", """{"code":null}""") is Parsed.Err)
        assertTrue(CommandRouter.parse("send_sms", """{"to":null,"text":"hi"}""") is Parsed.Err)
        assertTrue(CommandRouter.parse("text", """{"text":null}""") is Parsed.Err)
    }
}
```

Тест `an explicit null is not a value` на JVM не краснеет: в test-скоупе лежит
эталонный `org.json`, который для явного `null` возвращает пустую строку, тогда
как Android-овский `JSONObject` возвращает строку `"null"`. На старой реализации
краснеет тест `a field that is not a string is refused` — эталонный `org.json`
отдаёт число как строку, и старая проверка его принимала. Оба нужны: первый
фиксирует контракт, второй ловит расхождение, которое видно только на устройстве.

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*CommandRouterTest*' --no-daemon`
Expected: FAILED — `Unresolved reference: CommandRouter`.

- [ ] **Step 3: Реализовать**

```kotlin
package com.callagent.gateway.fleet

import org.json.JSONObject

/** A command the panel asked the device to carry out. */
sealed class FleetCommand {
    data class SendSms(val to: String, val text: String) : FleetCommand()
    data class Ussd(val code: String) : FleetCommand()
    data class Journal(val limit: Int) : FleetCommand()
    data class SmsHistory(val limit: Int) : FleetCommand()
    data class CaptureFrame(val width: Int) : FleetCommand()
    data class Tap(val x: Int, val y: Int) : FleetCommand()
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Int) : FleetCommand()
    data class Key(val code: Int) : FleetCommand()
    data class Text(val text: String) : FleetCommand()
    data object ListenStart : FleetCommand()
    data object ListenStop : FleetCommand()
}

/** The result of reading a command: either a command or a reason. */
sealed class Parsed {
    data class Ok(val command: FleetCommand) : Parsed()
    data class Err(val reason: String) : Parsed()
}

/**
 * Turns the panel's command into something the device can carry out.
 *
 * Shapes and types are checked here, before the command reaches anything that
 * touches the radio: a field that is not a string, or a tap that names a
 * negative coordinate, gets an error, not a stray event.  Bounds against the
 * real screen stay with the executor — the parser does not know the size.
 */
object CommandRouter {

    /** How many entries the panel may ask for at once. */
    const val MAX_LIMIT = 500

    fun parse(name: String, argsJson: String): Parsed {
        val args = try {
            JSONObject(argsJson.ifBlank { "{}" })
        } catch (e: Exception) {
            return Parsed.Err("arguments are not JSON: ${e.message}")
        }
        return when (name) {
            "send_sms" -> {
                val to = text(args, "to").trim()
                val body = text(args, "text")
                if (to.isEmpty()) Parsed.Err("no recipient") else Parsed.Ok(FleetCommand.SendSms(to, body))
            }
            "ussd" -> {
                val code = text(args, "code").trim()
                if (code.isEmpty()) Parsed.Err("no code") else Parsed.Ok(FleetCommand.Ussd(code))
            }
            "journal" -> Parsed.Ok(FleetCommand.Journal(limit(args)))
            "sms_history" -> Parsed.Ok(FleetCommand.SmsHistory(limit(args)))
            "capture_frame" -> {
                val width = args.optInt("width", 480)
                if (width !in 240..1080) Parsed.Err("width out of range")
                else Parsed.Ok(FleetCommand.CaptureFrame(width))
            }
            "tap" -> {
                val x = args.optInt("x", -1)
                val y = args.optInt("y", -1)
                if (x < 0 || y < 0) Parsed.Err("tap outside the screen")
                else Parsed.Ok(FleetCommand.Tap(x, y))
            }
            "swipe" -> {
                val x1 = args.optInt("x1", -1); val y1 = args.optInt("y1", -1)
                val x2 = args.optInt("x2", -1); val y2 = args.optInt("y2", -1)
                if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) Parsed.Err("swipe outside the screen")
                else Parsed.Ok(FleetCommand.Swipe(x1, y1, x2, y2, args.optInt("duration_ms", 300)))
            }
            "key" -> {
                val code = args.optInt("code", -1)
                if (code < 0) Parsed.Err("no key code") else Parsed.Ok(FleetCommand.Key(code))
            }
            "text" -> {
                val body = text(args, "text")
                if (body.isEmpty()) Parsed.Err("no text") else Parsed.Ok(FleetCommand.Text(body))
            }
            "listen_start" -> Parsed.Ok(FleetCommand.ListenStart)
            "listen_stop" -> Parsed.Ok(FleetCommand.ListenStop)
            else -> Parsed.Err("unknown command '$name'")
        }
    }

    /**
     * A string field, or "" when it is absent, null or not a string.
     *
     * The value itself is read instead of asking org.json for a string:
     * Android's JSONObject turns an explicit null into the text "null", so
     * optString alone would let a panel dial the USSD code "null".
     */
    private fun text(args: JSONObject, key: String): String {
        val value = args.opt(key)
        return if (value is String) value else ""
    }

    private fun limit(args: JSONObject): Int =
        args.optInt("limit", 100).coerceIn(1, MAX_LIMIT)
}
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `./gradlew testDebugUnitTest --tests '*CommandRouterTest*' --no-daemon`
Expected: BUILD SUCCESSFUL, 8 тестов зелёные.

- [ ] **Step 5: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/CommandRouter.kt \
        app/src/test/java/com/callagent/gateway/fleet/CommandRouterTest.kt
git commit -m "feat(fleet): разбор команд панели"
```

---

### Task 5: Раздел «Fleet» в настройках приложения

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/FleetSettings.kt`
- Modify: `app/src/main/res/layout/activity_main.xml` (добавить секцию Fleet)
- Modify: `app/src/main/res/values/themes.xml` (стили `CfgRow` и `CfgHint`)
- Modify: `app/src/main/java/com/callagent/gateway/MainActivity.kt` (поле, кнопка «Сопрячь», чекбокс, строка состояния)

**Порядок:** реализуется **после Task 6**. Шаг 4 вызывает `FleetClient` и
`client.pair(...)`, а этот класс создаёт Task 6 — до него шаг 4 не компилируется.
Сам Task 6 от Task 5 не зависит (ему нужен только `FleetConfig`), поэтому задачи
меняются местами без изменения содержания каждой.

**Interfaces:**
- Consumes: `FleetConfig.normalizeServerUrl`, `FleetConfig.isValidPairingCode`.
- Produces: `FleetSettings` — хранилище в `SharedPreferences("fleet")`: `serverUrl`, `deviceId`, `deviceSecret`, `deviceName`, `enabled`. Методы: `load(context)`, `save(context, ...)`, `clearSecret(context)`. Плюс `FleetSettings.PREFS = "fleet"`, ключи `server_url`, `device_id`, `device_secret`, `device_name`, `enabled`.

- [ ] **Step 1: Написать падающий тест**

Тест на чистую часть — нормализацию адреса уже покрыта в Task 3; здесь тест на то, что пара «адрес + код» принимается, а «адрес без https» — нет. Файл `app/src/test/java/com/callagent/gateway/fleet/FleetSettingsTest.kt`:

```kotlin
package com.callagent.gateway.fleet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetSettingsTest {

    @Test
    fun `a panel is usable when it has an address and a pairing code`() {
        assertTrue(FleetSettings.isReady("https://fleet.example.com", "123456"))
    }

    @Test
    fun `without an address there is nothing to talk to`() {
        assertFalse(FleetSettings.isReady("", "123456"))
        assertFalse(FleetSettings.isReady("not a url", "123456"))
    }

    @Test
    fun `a wrong pairing code is not usable`() {
        assertFalse(FleetSettings.isReady("https://fleet.example.com", "12345"))
    }
}
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*FleetSettingsTest*' --no-daemon`
Expected: FAILED — `Unresolved reference: FleetSettings`.

- [ ] **Step 3: Реализовать хранилище**

```kotlin
package com.callagent.gateway.fleet

import android.content.Context

/**
 * Where the device keeps what it needs to talk to the panel.
 *
 * The secret lives here and nowhere else.  Losing it means pairing the device
 * again, which is the point: the panel can revoke a device by refusing it.
 */
class FleetSettings(
    val serverUrl: String,
    val deviceId: String,
    val deviceSecret: String,
    val deviceName: String,
    val enabled: Boolean
) {
    val paired: Boolean get() = deviceId.isNotEmpty() && deviceSecret.isNotEmpty()

    companion object {
        const val PREFS = "fleet"
        private const val KEY_URL = "server_url"
        private const val KEY_ID = "device_id"
        private const val KEY_SECRET = "device_secret"
        private const val KEY_NAME = "device_name"
        private const val KEY_ENABLED = "enabled"

        /** Both an address and a well-formed code are needed to pair. */
        fun isReady(serverUrl: String, pairingCode: String): Boolean =
            FleetConfig.normalizeServerUrl(serverUrl) != null &&
                FleetConfig.isValidPairingCode(pairingCode)

        fun load(context: Context): FleetSettings {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return FleetSettings(
                serverUrl = prefs.getString(KEY_URL, "").orEmpty(),
                deviceId = prefs.getString(KEY_ID, "").orEmpty(),
                deviceSecret = prefs.getString(KEY_SECRET, "").orEmpty(),
                deviceName = prefs.getString(KEY_NAME, "").orEmpty(),
                enabled = prefs.getBoolean(KEY_ENABLED, false)
            )
        }

        fun save(
            context: Context,
            serverUrl: String,
            deviceId: String,
            deviceSecret: String,
            deviceName: String,
            enabled: Boolean
        ) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_URL, serverUrl)
                .putString(KEY_ID, deviceId)
                .putString(KEY_SECRET, deviceSecret)
                .putString(KEY_NAME, deviceName)
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }

        /** Forget the secret: the device has to be paired again. */
        fun clearSecret(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_SECRET)
                .apply()
        }
    }
}
```

- [ ] **Step 4: Разметка и экран**

Сначала стили, которых в проекте ещё нет: `CfgRow` — горизонтальный ряд под
кнопку и чекбокс, `CfgHint` — мелкая строка состояния под полями. Добавить в
`app/src/main/res/values/themes.xml` рядом с `CfgLabel` и `CfgField` (в
`values-v26` их дублировать не нужно — там переопределён только `CfgField`):

```xml
    <!-- Fleet row: the pair button next to its checkbox -->
    <style name="CfgRow">
        <item name="android:layout_width">match_parent</item>
        <item name="android:layout_height">wrap_content</item>
        <item name="android:orientation">horizontal</item>
        <item name="android:layout_marginTop">8dp</item>
    </style>

    <!-- Small status line under the settings fields -->
    <style name="CfgHint">
        <item name="android:layout_width">match_parent</item>
        <item name="android:layout_height">wrap_content</item>
        <item name="android:textSize">12sp</item>
        <item name="android:textColor">@color/text_hint</item>
        <item name="android:layout_marginTop">4dp</item>
    </style>
```

В `activity_main.xml` добавить после блока Own number:

```xml
<TextView style="@style/CfgLabel" android:text="Fleet panel" />
<EditText android:id="@+id/etFleetUrl" style="@style/CfgField"
    android:hint="fleet.example.com" android:inputType="textUri"
    android:importantForAutofill="no" />
<EditText android:id="@+id/etFleetName" style="@style/CfgField"
    android:hint="Device name, e.g. Bandit-1001" android:inputType="text"
    android:importantForAutofill="no" />
<EditText android:id="@+id/etFleetPairCode" style="@style/CfgField"
    android:hint="Pairing code from the panel" android:inputType="number"
    android:importantForAutofill="no" />
<LinearLayout style="@style/CfgRow">
    <Button android:id="@+id/btnFleetPair" android:text="Pair with the panel"
        android:layout_width="wrap_content" android:layout_height="wrap_content" />
    <CheckBox android:id="@+id/cbFleetEnabled" android:text="Report to the panel"
        android:layout_width="wrap_content" android:layout_height="wrap_content" />
</LinearLayout>
<TextView android:id="@+id/tvFleetState" style="@style/CfgHint"
    android:text="Not paired" />
```

В `MainActivity`:
- в `openConfigView()` — заполнить поля из `FleetSettings.load(this)`, чекбокс
  `cbFleetEnabled`, а `tvFleetState` показать как «Paired: `<id>`», если
  `FleetSettings.load(this).paired`, иначе «Not paired»; пока привязка идёт
  (см. ниже), кнопка `btnFleetPair` остаётся выключенной, а `tvFleetState`
  показывает «Pairing…»;
- чекбокс `cbFleetEnabled` — при переключении флаг сохраняется сразу:
  `FleetSettings.save(this, s.serverUrl, s.deviceId, s.deviceSecret, s.deviceName, isChecked)`,
  где `s = FleetSettings.load(this)`. Флаг читает агент (Task 8), поэтому снятый
  чекбокс — это и есть «выключить агента одной кнопкой в настройках»
  (спецификация §12); без сопряжения он лишь запоминает намерение;
- кнопка `btnFleetPair` — проверить `FleetSettings.isReady(url, code)`, иначе показать
  тост с причиной; если привязка уже идёт — тост «Pairing is already in progress»
  и ничего не отправлять;
- при успехе (в отдельном потоке, чтобы не блокировать UI):
  1. `val secret = FleetConfig.newDeviceSecret()`;
  2. `val client = FleetClient(url, "", secret, SipTrustProvider.current(this))`;
  3. `val deviceId = client.pair(code, name, Build.MODEL, Build.VERSION.RELEASE, BuildConfig.VERSION_NAME)` —
     панель назначает идентификатор линии и отвечает им;
  4. `FleetSettings.save(this, url, deviceId, secret, name, enabled = enabledAtStart)` —
     `enabledAtStart` читается с чекбокса **до** запуска потока, не из потока;
  5. `tvFleetState` → «Paired: `<deviceId>`», поле кода очистить.

Поток привязки — именованный демон: `Thread({ … }, "fleet-pair").apply { isDaemon = true; start() }`.
Признак «привязка идёт» — `@Volatile`-флаг в `companion object` `MainActivity`: пока он
взведён, `openConfigView()` не включает кнопку заново. Иначе пересоздание экрана
(поворот, возврат из фона) посреди привязки оставит кнопку активной, и второй тап
отправит второй `/agent/pair` с тем же одноразовым кодом.

Привязку делает интерфейс, а не агент: агент — это только ритм «отчёт → команда».
`FleetSettings.clearSecret(context)` в этой задаче к UI не подключается: отозвать
устройство панель может сама, отказав ему по секрету.

- [ ] **Step 5: Убедиться, что тест проходит и проект собирается**

Run: `./gradlew testDebugUnitTest --tests '*FleetSettingsTest*' --no-daemon`
Expected: BUILD SUCCESSFUL, 3 теста зелёные.

Run: `./gradlew assembleDebug --no-daemon`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/FleetSettings.kt \
        app/src/test/java/com/callagent/gateway/fleet/FleetSettingsTest.kt \
        app/src/main/res/layout/activity_main.xml \
        app/src/main/res/values/themes.xml \
        app/src/main/java/com/callagent/gateway/MainActivity.kt
git commit -m "feat(fleet): раздел настроек панели и привязка устройства"
```

---

### Task 6: HTTP-клиент агента

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/FleetClient.kt`
- Test: `app/src/test/java/com/callagent/gateway/fleet/FleetClientTest.kt`

**Interfaces:**
- Consumes: `FleetConfig`.
- Produces:
  ```kotlin
  class FleetClient(
      private val baseUrl: String,
      private val deviceId: String,
      private val deviceSecret: String,
      private val trust: SipTrust? = null
  ) {
      fun pair(code: String, name: String, model: String, os: String, appVersion: String): String
      fun hello(name: String, model: String, os: String, appVersion: String): Boolean
      fun postStatus(json: String): Boolean
      fun postResult(json: String): Boolean
      fun pollCommand(timeoutMs: Int): String?      // null when there is nothing to do
      fun openStream(channel: String): InputStream?  // a long-lived chunked body
      fun close()
  }
  ```
  `pair` returns the device id the panel assigned (the panel owns the line
  identity; the phone learns it here), or throws `IllegalStateException` with the
  panel's message.  Before pairing `deviceId` is empty — it is filled in from
  the answer.

- [ ] **Step 1: Написать падающий тест**

Тест поднимает локальный HTTP-сервер и проверяет пути, заголовок авторизации и разбор ответа. Образец ниже написан на `com.sun.net.httpserver.HttpServer` — в этом проекте он **не компилируется**: модуль JDK `jdk.httpserver` отсутствует в compile classpath unit-тестов AGP (там `android.jar`), и файл с таким импортом не даёт запуститься ни одному тесту модуля. Поэтому исполнитель пишет тот же тест на минимальном сервере из `java.net.ServerSocket` (он есть в `android.jar`, новых зависимостей не требуется), сохраняя без изменений имена четырёх тестов, клиент `FleetClient("http://127.0.0.1:<порт>", "gw-test", "secret-value")` и все утверждения образца.

**Правка раунда 1 (ревью).** К четырём тестам образца добавляются два теста на `pair`,
который в образце не покрыт вовсе:

5. `a pairing answer fills in the device id` — сервер отвечает `200` с телом
   `{"device_id":"gw-1"}`; `client().pair("123456", "Bandit-1001", "Pixel 4a", "13", "1.4.29")`
   возвращает `"gw-1"`, а следующий за ним `hello(...)` уходит с `"device_id":"gw-1"`
   в теле.
6. `a refused pairing carries the panel's reason` — сервер отвечает `400` с телом
   `{"detail":"bad or expired code"}`; `pair(...)` бросает `IllegalStateException`,
   в сообщении которого есть `bad or expired code`.

```kotlin
package com.callagent.gateway.fleet

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

class FleetClientTest {

    private lateinit var server: HttpServer
    private var lastPath: String = ""
    private var lastAuth: String? = null
    private var lastBody: String = ""
    private var statusResponse: String = "{\"ok\":true}"

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            lastPath = exchange.requestURI.path
            lastAuth = exchange.requestHeaders.getFirst("Authorization")
            lastBody = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val bytes = statusResponse.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun client() = FleetClient(
        "http://127.0.0.1:${server.address.port}", "gw-test", "secret-value"
    )

    @Test
    fun `the status goes to the status endpoint with the secret`() {
        assertTrue(client().postStatus("""{"battery":50}"""))
        assertEquals("/agent/status", lastPath)
        assertEquals("Bearer secret-value", lastAuth)
        assertTrue(lastBody.contains("battery"))
    }

    @Test
    fun `a failed status is reported as a failure`() {
        server.removeContext("/")
        server.createContext("/") { exchange ->
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        assertTrue(!client().postStatus("{}"))
    }

    @Test
    fun `nothing to do is reported as null`() {
        statusResponse = ""
        assertNull(client().pollCommand(1000))
    }

    @Test
    fun `a command comes back as text`() {
        statusResponse = """{"command":"listen_start"}"""
        assertEquals("""{"command":"listen_start"}""", client().pollCommand(1000))
        assertEquals("/agent/poll", lastPath)
    }
}
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*FleetClientTest*' --no-daemon`
Expected: FAILED — `Unresolved reference: FleetClient`.

- [ ] **Step 3: Реализовать клиент**

**Правка раунда 1 (ревью).** В блоке ниже исполнитель исправляет три дефекта,
остальное оставляет без изменений:

1. `pair()` обязан сообщать причину панели. Сейчас на статусе ≥ 400
   `connection.inputStream` бросает исключение, `post()` уходит в `catch` и возвращает
   `""`, тело ошибки не читается, и `pair` выбрасывает зашитый текст
   «the panel did not assign a device». Нужно читать `connection.errorStream` и на не-2xx
   выбрасывать `IllegalStateException` с причиной панели: полем `detail` (его отдаёт
   FastAPI) или `error`, а если их нет — самим телом. Контракт
   `postStatus`/`postResult`/`hello` не меняется: на не-2xx они по-прежнему возвращают
   `false`, то есть тело ошибки не должно превращать отказ в успех.
2. `deviceId` заполняется из ответа панели. Сейчас это `val` конструктора, `pair`
   возвращает идентификатор и нигде его не сохраняет, а `hello` сериализует значение
   конструктора — после привязки уходит `"device_id":""`. Нужно, чтобы `pair` сохранял
   полученный идентификатор в клиенте.
3. Флаг `authenticate` удаляется. Он объявлен и не читается (компилятор это помечает),
   поэтому `/agent/pair` уходит с заголовком `Authorization`, хотя вызов передаёт
   `authenticate = false`. Заголовок остаётся на всех запросах, включая привязку:
   панель (Task 12) на `/agent/pair` его не проверяет — устройство опознаётся по секрету
   из тела. Комментарий в `pair` должен говорить об этом прямо.

```kotlin
package com.callagent.gateway.fleet

import com.callagent.gateway.sip.SipTrust
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The device's side of the panel connection.
 *
 * Plain HTTPS: the same client the update check uses, with the panel's
 * certificate trusted the way SIP's is — through [SipTrust], so an imported
 * private CA works for both.
 */
class FleetClient(
    private val baseUrl: String,
    private val deviceId: String,
    private val deviceSecret: String,
    private val trust: SipTrust? = null
) {

    /** How long a call may take before it is given up on. */
    private val timeoutMs = 15_000

    @Throws(Exception::class)
    fun pair(
        code: String,
        name: String,
        model: String,
        os: String,
        appVersion: String
    ): String {
        // The device id is not sent: the panel owns the line identity and
        // answers with it.  Every value goes through JSONObject.quote — the
        // name is typed by a human and may contain a quote or a newline.
        val body = """{"code":${JSONObject.quote(code)},""" +
            """"device_secret":${JSONObject.quote(deviceSecret)},""" +
            """"name":${JSONObject.quote(name)},"model":${JSONObject.quote(model)},""" +
            """"os":${JSONObject.quote(os)},"app_version":${JSONObject.quote(appVersion)}}"""
        val response = post("/agent/pair", body, authenticate = false)
        val id = extract(response, "device_id")
        if (id.isEmpty()) throw IllegalStateException("the panel did not assign a device")
        return id
    }

    fun hello(name: String, model: String, os: String, appVersion: String): Boolean =
        post(
            "/agent/hello",
            """{"device_id":${JSONObject.quote(deviceId)},"name":${JSONObject.quote(name)},""" +
                """"model":${JSONObject.quote(model)},"os":${JSONObject.quote(os)},""" +
                """"app_version":${JSONObject.quote(appVersion)}}"""
        ).isNotEmpty()

    fun postStatus(json: String): Boolean = post("/agent/status", json).isNotEmpty()

    fun postResult(json: String): Boolean = post("/agent/result", json).isNotEmpty()

    /** The next command, or null when the panel had none. */
    fun pollCommand(timeoutMs: Int): String? {
        val connection = open("/agent/poll?timeout=" + (timeoutMs / 1000), timeoutMs + 5000)
            ?: return null
        return try {
            val text = connection.inputStream.bufferedReader().readText().trim()
            if (text.isEmpty()) null else text
        } catch (e: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    /** The body of a long-lived stream; the caller reads it to the end. */
    fun openStream(channel: String): InputStream? {
        val connection = open("/agent/stream?channel=$channel", 0) ?: return null
        return try {
            connection.inputStream
        } catch (e: Exception) {
            connection.disconnect()
            null
        }
    }

    fun close() {}

    private fun post(path: String, body: String, authenticate: Boolean = true): String {
        val connection = open(path, timeoutMs) ?: return ""
        return try {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val text = connection.inputStream.bufferedReader().readText()
            if (connection.responseCode in 200..299) text else ""
        } catch (e: Exception) {
            ""
        } finally {
            connection.disconnect()
        }
    }

    private fun open(path: String, readTimeoutMs: Int): HttpURLConnection? = try {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        if (connection is HttpsURLConnection && trust != null) {
            connection.sslSocketFactory = trust.socketFactory()
        }
        connection.requestMethod = if (path.contains("stream") || path.contains("poll")) "GET" else "POST"
        connection.connectTimeout = timeoutMs
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("Authorization", "Bearer $deviceSecret")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("User-Agent", "devicetools")
        // Not connected here on purpose: setDoOutput() throws once the
        // connection is open, and post() sets it after open() returns.
        connection
    } catch (e: Exception) {
        null
    }

    private fun extract(json: String, key: String): String = try {
        org.json.JSONObject(json).optString(key)
    } catch (e: Exception) {
        ""
    }
}
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `./gradlew testDebugUnitTest --tests '*FleetClientTest*' --no-daemon`
Expected: BUILD SUCCESSFUL, 6 тестов зелёные.

- [ ] **Step 5: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/FleetClient.kt \
        app/src/test/java/com/callagent/gateway/fleet/FleetClientTest.kt
git commit -m "feat(fleet): HTTP-клиент панели"
```

---

### Task 7: Сборщик телеметрии

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/TelemetrySource.kt`
- Create: `app/src/main/java/com/callagent/gateway/fleet/TelemetryCollector.kt`
- Modify: `app/src/main/java/com/callagent/gateway/fleet/FleetStatus.kt` (добавить `networkTypeOf` как чистую функцию, если нужно)

**Interfaces:**
- Consumes: `FleetStatus`, `SimStatus`, `FleetSettings` (Task 5).
- Produces:
  ```kotlin
  /**
   * Everything the panel needs to know about the phone — without an Android
   * Context.
   *
   * The agent depends on this interface, not on the platform: the agent can
   * then be tested on a plain JVM, and it never holds a Context it could
   * misuse.
   */
  interface TelemetrySource {
      fun deviceId(): String
      fun deviceName(): String
      fun model(): String
      fun androidRelease(): String
      fun appVersion(): String
      fun battery(): Pair<Int, Boolean>       // percent, charging
      fun sims(): List<SimStatus>
  }

  class TelemetryCollector(private val context: Context) : TelemetrySource {
      override fun deviceId(): String
      override fun deviceName(): String
      override fun model(): String
      override fun androidRelease(): String
      override fun appVersion(): String
      override fun battery(): Pair<Int, Boolean>
      override fun sims(): List<SimStatus>
      fun networkType(slot: Int): String
  }
  ```
  `networkType` — «5G», «LTE», «HSPA», «UMTS», «EDGE», «нет сети».
  `deviceId()` и `deviceName()` берутся из `FleetSettings` (Task 5), остальное —
  из платформы.

- [ ] **Step 1: Написать падающий тест**

Android-часть в JVM-тестах не проверяется, поэтому тест идёт на чистую функцию определения типа сети:

```kotlin
package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkTypeTest {

    @Test
    fun `the network type is named`() {
        assertEquals("5G", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_NR))
        assertEquals("LTE", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_LTE))
        assertEquals("HSPA", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP))
        assertEquals("нет сети", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_UNKNOWN))
    }
}
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*NetworkTypeTest*' --no-daemon`
Expected: FAILED — `Unresolved reference: FleetNetwork`.

- [ ] **Step 3: Реализовать**

В `FleetStatus.kt` добавить объект:

```kotlin
/** The network generation a SIM is on, in words the panel shows. */
object FleetNetwork {

    fun name(networkType: Int): String = when (networkType) {
        android.telephony.TelephonyManager.NETWORK_TYPE_NR -> "5G"
        android.telephony.TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
        android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP,
        android.telephony.TelephonyManager.NETWORK_TYPE_HSPA,
        android.telephony.TelephonyManager.NETWORK_TYPE_HSDPA,
        android.telephony.TelephonyManager.NETWORK_TYPE_UMTS -> "HSPA"
        android.telephony.TelephonyManager.NETWORK_TYPE_GPRS,
        android.telephony.TelephonyManager.NETWORK_TYPE_EDGE -> "EDGE"
        android.telephony.TelephonyManager.NETWORK_TYPE_CDMA -> "CDMA"
        else -> "нет сети"
    }
}
```

`TelemetryCollector` — тонкий слой над платформой: `BatteryManager.getIntProperty(BATTERY_PROPERTY_CAPACITY)` и `isCharging` из `ACTION_BATTERY_CHANGED`; SIM — `SubscriptionManager.getActiveSubscriptionInfoList()` (оператор, номер, `simSlotIndex`, `subscriptionId`), уровень — `CellInfo` через `TelephonyManager.createForSubscriptionId(subId).cellInfo` (берётся `dbm` у `CellInfoLte`/`CellInfoWcdma`/`CellInfoGsm`/`CellInfoNr`).

Три требования, которых нет в коде выше, но без которых карточка линии врёт:

- **Нет сервиса — `dbm = null` и `networkType` = «нет сети».** `FleetStatusJson.signalLabel` выводит «нет сети» только из `dbm == null` (Task 2), поэтому при `hasService = false` слово сигнала на карточке появиться не должно.
- **Платформа может отказать.** Любой вызов (`getActiveSubscriptionInfoList`, `cellInfo`, `getNumber`) может бросить `SecurityException` или вернуть `null`/пустой список — коллектор обязан деградировать (пустой список, `dbm = null`), а не падать: агент работает в фоновом потоке, и падение убьёт его.
- **`CellInfoNr` существует только с API 29**, а `minSdk` — 24: обращение к классу на более старом устройстве требует проверки `Build.VERSION.SDK_INT`.

`TelemetrySource.kt` — интерфейс выше, без платформенных импортов:

```kotlin
package com.callagent.gateway.fleet

/**
 * Everything the panel needs to know about the phone — without an Android
 * Context.
 *
 * The agent depends on this interface, not on the platform: the agent can
 * then be tested on a plain JVM, and it never holds a Context it could
 * misuse.
 */
interface TelemetrySource {
    fun deviceId(): String
    fun deviceName(): String
    fun model(): String
    fun androidRelease(): String
    fun appVersion(): String
    fun battery(): Pair<Int, Boolean>       // percent, charging
    fun sims(): List<SimStatus>
}
```

- [ ] **Step 4: Убедиться, что тест проходит и проект собирается**

Run: `./gradlew testDebugUnitTest --tests '*NetworkTypeTest*' --no-daemon`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/ \
        app/src/test/java/com/callagent/gateway/fleet/NetworkTypeTest.kt
git commit -m "feat(fleet): сбор телеметрии — заряд, SIM, сеть"
```

---

### Task 8: Агент и его изоляция от SIP-моста

**Files:**
- Create: `app/src/main/java/com/callagent/gateway/fleet/FleetHost.kt`
- Create: `app/src/main/java/com/callagent/gateway/fleet/FleetAgent.kt`
- Test: `app/src/test/java/com/callagent/gateway/fleet/FleetAgentTest.kt`
- Modify: `app/src/main/java/com/callagent/gateway/service/GatewayService.kt` (старт/стоп агента)

**Interfaces:**
- Consumes: `FleetClient`, `CommandRouter`, `FleetStatus`, `TelemetrySource`, `FleetSettings`.
- Produces:
  ```kotlin
  interface FleetHost {
      fun sipRegistered(): Boolean
      fun bridgeStateName(): String
      fun onlineSinceMs(): Long
      fun journal(limit: Int): List<String>        // готовые строки JSON
      fun sendSms(to: String, text: String): String  // id сообщения
      fun sendUssd(code: String): String            // ответ оператора
  }

  class FleetAgent(
      private val telemetry: TelemetrySource,
      private val host: FleetHost,
      private val client: FleetClient?
  ) {
      fun start()
      fun stop()
      val running: Boolean
      fun statusLine(): String      // «Connected», «Waiting for the panel», «Off»
      fun tick()                    // один проход цикла — чтобы им мог управлять тест
      fun handle(commandJson: String)
  }
  ```
  `FleetAgent` выполняет команды, которые не трогают радио, сам; команды
  `send_sms` и `ussd` передаёт в `FleetHost` (там, где уже есть доступ к
  `SmsOutbox` и `GsmCallManager`).
  У агента **нет `Context`**: всё, что он знает о телефоне, приходит через
  `TelemetrySource`. Так агент тестируется на обычной JVM и не может случайно
  дотянуться до настроек, файлов и радио.

- [ ] **Step 1: Написать падающий тест**

Ключевое свойство — изоляция: исключение внутри агента не должно его убить и
не должно влиять на хост. При `client == null` метод `tick()` выходит раньше,
чем обращается к хосту, поэтому изоляция проверяется через `handle()` —
четвёртый тест ниже.

```kotlin
package com.callagent.gateway.fleet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetAgentTest {

    /** A telemetry source that fails every call the agent might make. */
    private class BrokenTelemetry : TelemetrySource {
        override fun deviceId(): String = throw RuntimeException("device is down")
        override fun deviceName(): String = throw RuntimeException("device is down")
        override fun model(): String = throw RuntimeException("device is down")
        override fun androidRelease(): String = throw RuntimeException("device is down")
        override fun appVersion(): String = throw RuntimeException("device is down")
        override fun battery(): Pair<Int, Boolean> = throw RuntimeException("device is down")
        override fun sims(): List<SimStatus> = throw RuntimeException("device is down")
    }

    /** A host that fails every call the agent might make. */
    private class BrokenHost : FleetHost {
        override fun sipRegistered(): Boolean = throw RuntimeException("host is down")
        override fun bridgeStateName(): String = throw RuntimeException("host is down")
        override fun onlineSinceMs(): Long = throw RuntimeException("host is down")
        override fun journal(limit: Int): List<String> = throw RuntimeException("host is down")
        override fun sendSms(to: String, text: String): String = throw RuntimeException("host is down")
        override fun sendUssd(code: String): String = throw RuntimeException("host is down")
    }

    /** A host that fails the way the platform does: with an Error, not an
     *  Exception — a method that vanished on an older release throws
     *  NoSuchMethodError, and catch (e: Exception) does not contain it. */
    private class ErrorHost : FleetHost {
        override fun sipRegistered(): Boolean = throw NoSuchMethodError("platform method is gone")
        override fun bridgeStateName(): String = throw NoSuchMethodError("platform method is gone")
        override fun onlineSinceMs(): Long = throw NoSuchMethodError("platform method is gone")
        override fun journal(limit: Int): List<String> = throw NoSuchMethodError("platform method is gone")
        override fun sendSms(to: String, text: String): String = throw NoSuchMethodError("platform method is gone")
        override fun sendUssd(code: String): String = throw NoSuchMethodError("platform method is gone")
    }

    @Test
    fun `a failing host does not stop the agent`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        agent.start()
        agent.tick()
        assertTrue(agent.running)
        agent.stop()
    }

    @Test
    fun `the agent says when it is not connected`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        assertEquals("Off", agent.statusLine())
        agent.start()
        agent.tick()
        assertEquals("Waiting for the panel", agent.statusLine())
        agent.stop()
    }

    @Test
    fun `stopping the agent is final`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        agent.start()
        agent.stop()
        agent.tick()
        assertTrue(!agent.running)
    }

    @Test
    fun `a failing host cannot take the agent down`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        agent.start()
        // send_sms is the command the agent hands to the host, and the host
        // throws: handle() has to swallow it, so nothing escapes and the
        // agent stays alive.
        agent.handle("""{"command":"send_sms","args":{"to":"+79001234567","text":"hi"}}""")
        assertTrue(agent.running)
        agent.stop()
    }

    @Test
    fun `an Error in the host cannot take the agent down`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), ErrorHost())
        agent.start()
        // The platform fails with an Error, not an Exception: a method that
        // vanished on this release throws NoSuchMethodError.
        agent.handle("""{"command":"send_sms","args":{"to":"+79001234567","text":"hi"}}""")
        assertTrue(agent.running)
        agent.stop()
    }

    /** A host that records what the agent asked it to do. */
    private class CountingHost : FleetHost {
        var sendSmsCalls = 0
        override fun sipRegistered(): Boolean = false
        override fun bridgeStateName(): String = "IDLE"
        override fun onlineSinceMs(): Long = 0L
        override fun journal(limit: Int): List<String> = emptyList()
        override fun sendSms(to: String, text: String): String {
            sendSmsCalls++
            return "id"
        }
        override fun sendUssd(code: String): String = ""
    }

    @Test
    fun `a command that arrives after stop is not executed`() {
        // The long-poll sits in a socket read that interrupt() cannot abort,
        // so the worker can still come back holding a command after stop().
        val host = CountingHost()
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), host)
        agent.start()
        agent.stop()
        agent.handle("""{"command":"send_sms","args":{"to":"+79001234567","text":"hi"}}""")
        assertEquals(0, host.sendSmsCalls)
    }

    @Test
    fun `the journal result is a JSON array`() {
        val json = FleetAgent.journalResult(listOf("""{"n":"1"}""", """{"n":"2"}"""))
        assertEquals(2, JSONObject(json).getJSONArray("entries").length())
        val empty = FleetAgent.journalResult(emptyList())
        assertEquals(0, JSONObject(empty).getJSONArray("entries").length())
    }
}
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `./gradlew testDebugUnitTest --tests '*FleetAgentTest*' --no-daemon`
Expected: FAILED — `Unresolved reference: FleetAgent`.

- [ ] **Step 3: Реализовать агента**

`FleetHost.kt` — интерфейс выше. `FleetAgent.kt`:

```kotlin
package com.callagent.gateway.fleet

import android.util.Log
import org.json.JSONObject

/**
 * The device's half of the panel connection.
 *
 * It runs on its own thread and shares nothing with the SIP client except
 * the host interface, which it calls defensively: an exception — or an Error,
 * such as the NoSuchMethodError a platform method that vanished throws — is
 * caught here, logged, and the agent carries on.  A panel that asks for
 * something impossible must not be able to take the gateway down.
 *
 * There is no Context in here on purpose: the agent learns about the phone
 * through [TelemetrySource] and can therefore be tested on a plain JVM.
 */
class FleetAgent(
    private val telemetry: TelemetrySource,
    private val host: FleetHost,
    private val client: FleetClient?
) {

    @Volatile private var started = false
    @Volatile private var worker: Thread? = null
    @Volatile private var connected = false

    /** True from start() until stop(): the agent is meant to be alive. */
    val running: Boolean get() = started

    companion object {
        private const val TAG = "FleetAgent"

        /** How often the device reports what it is doing. */
        private const val STATUS_INTERVAL_MS = 30_000L

        /** How long to wait for a command before looking around again. */
        private const val POLL_TIMEOUT_MS = 25_000

        /**
         * The panel's answer to a journal command.  The entries are already
         * JSON objects; they go into an array, so an empty journal is `[]`
         * and never a broken document.
         */
        internal fun journalResult(entries: List<String>): String =
            """{"ok":true,"entries":[${entries.joinToString(",")}]}"""

        /** For tests: an agent with no network. */
        fun withoutNetwork(telemetry: TelemetrySource, host: FleetHost) =
            FleetAgent(telemetry, host, null)
    }

    fun start() {
        if (started) return
        started = true
        worker = Thread({ loop() }, "fleet-agent").apply { isDaemon = true; start() }
    }

    fun stop() {
        started = false
        worker?.interrupt()
        worker = null
        connected = false
    }

    fun statusLine(): String = when {
        !running -> "Off"
        connected -> "Connected"
        else -> "Waiting for the panel"
    }

    /** One pass of the loop, exposed so a test can drive it. */
    fun tick() {
        if (!started) return
        val link = client
        if (link == null) {
            connected = false
            return
        }
        try {
            sendStatus()
            connected = true
        } catch (e: Throwable) {
            Log.w(TAG, "status failed: ${e.message}")
            connected = false
        }
    }

    private fun loop() {
        while (!Thread.currentThread().isInterrupted) {
            try {
                tick()
                val command = client?.pollCommand(POLL_TIMEOUT_MS)
                if (command != null) handle(command)
                Thread.sleep(STATUS_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Throwable) {
                Log.w(TAG, "agent pass failed: ${e.message}")
                try { Thread.sleep(5_000) } catch (i: InterruptedException) { return }
            }
        }
    }

    private fun sendStatus() {
        val (percent, charging) = telemetry.battery()
        val status = FleetStatus(
            deviceId = telemetry.deviceId(),
            deviceName = telemetry.deviceName(),
            model = telemetry.model(),
            androidRelease = telemetry.androidRelease(),
            appVersion = telemetry.appVersion(),
            batteryPercent = percent,
            charging = charging,
            sims = telemetry.sims(),
            sipRegistered = host.sipRegistered(),
            bridgeState = host.bridgeStateName(),
            onlineSinceMs = host.onlineSinceMs(),
            collectedAtMs = System.currentTimeMillis()
        )
        client?.postStatus(FleetStatusJson.toJson(status))
    }

    /** Run one command; a failure is reported, never thrown. */
    fun handle(commandJson: String) {
        // A command polled just before stop() must not run after it: the
        // long-poll sits in a socket read that interrupt() cannot abort, so
        // the worker can still come back holding a command.
        if (!started) return
        try {
            val obj = JSONObject(commandJson)
            val name = obj.optString("command")
            // The panel sends the arguments as a JSON object, not as a string.
            val args = obj.optJSONObject("args")?.toString() ?: "{}"
            when (val parsed = CommandRouter.parse(name, args)) {
                is Parsed.Ok -> run(parsed.command)
                is Parsed.Err -> client?.postResult(
                    """{"ok":false,"error":${JSONObject.quote(parsed.reason)}}"""
                )
            }
        } catch (e: Throwable) {
            Log.w(TAG, "command failed: ${e.message}")
        }
    }

    private fun run(command: FleetCommand) {
        when (command) {
            is FleetCommand.SendSms -> {
                val id = host.sendSms(command.to, command.text)
                client?.postResult("""{"ok":true,"id":${JSONObject.quote(id)}}""")
            }
            is FleetCommand.Ussd -> {
                val response = host.sendUssd(command.code)
                client?.postResult("""{"ok":true,"response":${JSONObject.quote(response)}}""")
            }
            is FleetCommand.Journal -> {
                val entries = host.journal(command.limit)
                client?.postResult(journalResult(entries))
            }
            else -> client?.postResult("""{"ok":true}""")
        }
    }
}
```

`JSONObject.quote` — статический метод `org.json.JSONObject` (доступен с API 1), экранирует
строку для JSON. Никаких самописных «кавычек»: только системный API.

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `./gradlew testDebugUnitTest --tests '*FleetAgentTest*' --no-daemon`
Expected: BUILD SUCCESSFUL, 7 тестов зелёные.

- [ ] **Step 5: Подключить агента к сервису**

В `GatewayService`:
- в `onCreate` — если `FleetSettings.load(this).enabled` и задан адрес и секрет:

  ```kotlin
  val fleetSettings = FleetSettings.load(this)
  fleetAgent = FleetAgent(
      TelemetryCollector(this),
      this as FleetHost,
      FleetClient(
          fleetSettings.serverUrl,
          fleetSettings.deviceId,
          fleetSettings.deviceSecret,
          SipTrustProvider.current(this)
      )
  )
  fleetAgent.start()
  ```

- реализовать `FleetHost` на самом `GatewayService`:
  - `sipRegistered()` → `sipClient?.registered == true`;
  - `bridgeStateName()` → `orchestrator?.bridgeState?.name ?: "IDLE"`;
  - `onlineSinceMs()` → поле `onlineSince`;
  - `journal(limit)` → `CallLogStore.getEntries(this).take(limit).map { jsonOf(it) }`,
    где `jsonOf` собирает `JSONObject` с полями `direction`, `number`, `timestamp`,
    `duration`, `type`, `text`, `status` — записи `TYPE_CALL` и `TYPE_SMS` лежат
    в одном списке, отдельная история SMS не нужна;
  - `sendSms(to, text)` → `SmsOutbox.add(this, OutboundSms(SmsStore.newId(), to, text, subId))` + `dispatchOutbox()`; **и обязательно та же запись в журнал, которую пишет исходящий путь SIP** (`CallLogStore.addEntry` с `direction = "OUT"`, `type = TYPE_SMS`, `smsId = id`, `status = "pending"`, …). Без неё сообщение уходит в эфир, но не появляется в `journal()`, а отчёт о доставке (`SmsSendReceiver` → `CallLogStore.updateSms`) не находит запись с этим `smsId` и молча теряется;
  - `sendUssd(code)` → `GsmCallManager.sendUssd(this, code, subId) { response, failure -> … }` с ответом через `CountDownLatch` (таймаут 10 с). **Код перед отправкой готовится так же, как в пути UI** (`UssdRequest.prepare`: нормализация, белый список `^[0-9*#]+$`, предел 182 символа, завершающий `#`) — без завершающего `#` сеть держит сессию открытой и не отвечает, то есть валидный `*100` упрётся в таймаут.
  - `subId` в обоих случаях — `resolveSubscription(null, null)`: тот же выбор линии, что у исходящих SMS сервиса; второй способ выбора линии не заводить.
  - В `GatewayService` уже есть приватный `sendUssd(rawCode: String, subscriptionId: Int)` — он вещает результат и к `FleetHost` отношения не имеет: не переименовывать и не удалять (сигнатуры разные, это перегрузка).
- в `onDestroy` — `fleetAgent?.stop()`.

- **Сборка и запуск агента — в одном приватном методе** `applyFleetAgent()`. Его вызывает `onCreate`, и он же вызывается при изменении настроек Fleet (следующий пункт). Метод читает `FleetSettings.load(this)` и решает: `enabled` и адрес и секрет заданы → собрать (если ещё не собран) и запустить; иначе → остановить и обнулить ссылку. Метод целиком обёрнут в `catch (e: Throwable)` + `Log.w` и наружу не бросает: агент не имеет права уронить шлюз (`SipTrustProvider.current()` бросает `CertificateException` на битом импортированном PEM).
- **Выключатель в настройках действует сразу** — это требование спецификации («Агент отключается одной кнопкой в настройках»), а не «подействует после перезапуска сервиса». `MainActivity` при переключении чекбокса и после успешной привязки сообщает сервису, что настройки изменились, и агент пересобирается или останавливается без перезапуска шлюза.
- **Механизм сообщения выбирает исполнитель**, соблюдая два жёстких условия:
  1. Сообщение не должно поднимать шлюз: если сервис не запущен, переключение чекбокса не должно создавать сервис и регистрировать SIP (обычный `startService` с новым действием создаст сервис, если его нет).
  2. Обработка не должна блокировать UI-поток: сборка агента читает PEM-файл через `SipTrustProvider.current()`.
  Подходящие варианты — слушатель `SharedPreferences.OnSharedPreferenceChangeListener` на файле `FleetSettings.PREFS`, зарегистрированный сервисом (с отпиской в `onDestroy`), либо статическая ссылка на запущенный экземпляр сервиса. Выбранный механизм и причина записываются в отчёт.

- [ ] **Step 6: Закоммитить**

```bash
git add app/src/main/java/com/callagent/gateway/fleet/ \
        app/src/main/java/com/callagent/gateway/service/GatewayService.kt \
        app/src/main/java/com/callagent/gateway/MainActivity.kt \
        app/src/test/java/com/callagent/gateway/fleet/FleetAgentTest.kt
git commit -m "feat(fleet): агент телеметрии в сервисе шлюза"
```

---

### Task 9: Каркас панели: репозиторий, конфиг, база

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/pyproject.toml`
- Create: `~/Desktop/Minimax/fleet-console/app/__init__.py`
- Create: `~/Desktop/Minimax/fleet-console/app/config.py`
- Create: `~/Desktop/Minimax/fleet-console/app/db.py`
- Create: `~/Desktop/Minimax/fleet-console/app/schema.sql`
- Create: `~/Desktop/Minimax/fleet-console/app/hub.py`
- Create: `~/Desktop/Minimax/fleet-console/app/main.py`
- Create: `~/Desktop/Minimax/fleet-console/app/static/.gitkeep`
- Create: `~/Desktop/Minimax/fleet-console/app/templates/.gitkeep`
- Create: `~/Desktop/Minimax/fleet-console/tests/conftest.py`
- Create: `~/Desktop/Minimax/fleet-console/tests/test_db.py`
- Create: `~/Desktop/Minimax/fleet-console/tests/test_config.py`

**Interfaces:**
- Produces:
  - `app.config.Settings` — dataclass: `bot_token`, `bot_name`, `bootstrap_telegram_id`, `secret_key`, `db_path`, `base_url`, `session_max_age_sec`.
  - `app.config.load_settings(env: dict) -> Settings` — бросает `ValueError`, если `bot_token` или `secret_key` пустые.
  - `app.db.connect(path) -> sqlite3.Connection` — `row_factory = sqlite3.Row`, `PRAGMA journal_mode=WAL`, `PRAGMA foreign_keys=ON`.
  - `app.db.migrate(conn)` — применяет `schema.sql` (идемпотентно, `CREATE TABLE IF NOT EXISTS`).
  - `app.hub.Hub` — шина команд (потокобезопасные очереди на устройство). Создаётся здесь, чтобы `main.py` поднимался с первого шага; Task 12 добавляет к нему эндпойнты агента.
  - Схема таблиц: `users`, `telegram_identities`, `devices`, `device_grants`, `user_capabilities`, `pairing_codes`, `device_status`, `audit_log`.

- [ ] **Step 1: Написать падающий тест**

`tests/test_db.py`:

```python
import threading

from app.db import connect, migrate


def test_migration_creates_the_tables(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    names = {r["name"] for r in conn.execute(
        "SELECT name FROM sqlite_master WHERE type='table'")}
    assert {"users", "telegram_identities", "devices", "device_grants",
            "user_capabilities", "pairing_codes", "device_status",
            "audit_log"} <= names


def test_migration_is_idempotent(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    migrate(conn)
    assert conn.execute("SELECT COUNT(*) FROM users").fetchone()[0] == 0


def test_a_user_can_be_deleted(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    conn.execute("INSERT INTO users(id, display_name, role, created_at)"
                 " VALUES(1, 'Admin', 'admin', 0)")
    conn.execute("INSERT INTO users(id, display_name, role, created_at)"
                 " VALUES(2, 'Agent', 'agent', 0)")
    conn.execute("INSERT INTO devices(id, name, secret_hash)"
                 " VALUES('gw-1', 'Bandit-1001', 'hash')")
    conn.execute("INSERT INTO device_grants(user_id, device_id, granted_at,"
                 " granted_by) VALUES(2, 'gw-1', 0, 1)")
    conn.execute("INSERT INTO audit_log(at_ms, user_id, action)"
                 " VALUES(0, 1, 'login')")
    conn.commit()
    conn.execute("DELETE FROM users WHERE id = 1")
    conn.commit()
    # The audit trail survives the user; the grant survives and forgets who
    # gave it.  Without ON DELETE SET NULL the delete itself is refused.
    assert conn.execute("SELECT COUNT(*) FROM audit_log").fetchone()[0] == 1
    assert conn.execute("SELECT user_id FROM audit_log").fetchone()[0] is None
    assert conn.execute(
        "SELECT granted_by FROM device_grants").fetchone()[0] is None
    assert conn.execute("SELECT COUNT(*) FROM users").fetchone()[0] == 1


def test_threads_do_not_lose_writes_through_the_app_connection(tmp_path):
    from app.config import Settings
    from app.hub import Hub
    from app.main import create_app

    settings = Settings(bot_token="t", bootstrap_telegram_id="1",
                        secret_key="s", db_path=str(tmp_path / "fleet.db"),
                        base_url="http://testserver")
    app = create_app(settings=settings, hub=Hub())
    errors = []

    def worker(n):
        try:
            for i in range(25):
                app.state.db.execute(
                    "INSERT INTO audit_log(at_ms, action) VALUES(?, ?)",
                    (n * 100 + i, "write"))
                app.state.db.commit()
        except BaseException as exc:  # the test reports whatever went wrong
            errors.append(exc)

    threads = [threading.Thread(target=worker, args=(n,)) for n in range(4)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    assert errors == []
    assert app.state.db.execute(
        "SELECT COUNT(*) FROM audit_log").fetchone()[0] == 100


def test_threads_do_not_lose_writes_through_a_supplied_connection(tmp_path):
    from app.config import Settings
    from app.hub import Hub
    from app.main import create_app

    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    settings = Settings(bot_token="t", bootstrap_telegram_id="1",
                        secret_key="s", db_path=str(tmp_path / "fleet.db"),
                        base_url="http://testserver")
    # Seeded and deliberately not committed: the factory commits what the
    # caller handed in, so the app's own connections can see it.
    conn.execute("INSERT INTO audit_log(at_ms, action) VALUES(0, 'seed')")
    app = create_app(settings=settings, db=conn, hub=Hub())
    errors = []

    def worker(n):
        try:
            for i in range(25):
                app.state.db.execute(
                    "INSERT INTO audit_log(at_ms, action) VALUES(?, ?)",
                    (n * 100 + i, "write"))
                app.state.db.commit()
        except BaseException as exc:  # the test reports whatever went wrong
            errors.append(exc)

    threads = [threading.Thread(target=worker, args=(n,)) for n in range(4)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    assert errors == []
    # The caller's connection sees the app's writes; the app sees the seed.
    assert conn.execute("SELECT COUNT(*) FROM audit_log").fetchone()[0] == 101
    assert app.state.db.execute(
        "SELECT COUNT(*) FROM audit_log").fetchone()[0] == 101
```

`tests/test_config.py`:

```python
import pytest

from app.config import Settings, load_settings


def test_an_empty_database_path_is_refused():
    with pytest.raises(ValueError):
        load_settings({"FLEET_BOT_TOKEN": "t", "FLEET_SECRET_KEY": "s",
                       "FLEET_DB_PATH": ""})


def test_the_settings_do_not_print_their_secrets():
    settings = Settings(bot_token="bot-token-value", bootstrap_telegram_id="1",
                        secret_key="secret-key-value", db_path="data/fleet.db",
                        base_url="http://127.0.0.1:8080")
    text = repr(settings)
    assert "bot-token-value" not in text
    assert "secret-key-value" not in text
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `cd ~/Desktop/Minimax/fleet-console && python3 -m pytest tests -v`
Expected: FAILED — `ModuleNotFoundError: No module named 'app.db'` (tests/test_db.py) и `ModuleNotFoundError: No module named 'app.config'` (tests/test_config.py). `tests/conftest.py` на этом шаге ещё не создаётся: он импортирует `app.config` на уровне модуля и иначе перехватил бы падение.

- [ ] **Step 3: Реализовать**

`app/config.py`:

```python
import os
from dataclasses import dataclass, field


@dataclass(frozen=True)
class Settings:
    # repr=False: a traceback or a log line that renders the settings must
    # not print the bot token or the key that signs the sessions.
    bot_token: str = field(repr=False)
    bootstrap_telegram_id: str
    secret_key: str = field(repr=False)
    db_path: str
    base_url: str
    session_max_age_sec: int = 1800
    bot_name: str = ""


def load_settings(env=None) -> Settings:
    env = env if env is not None else os.environ
    bot_token = env.get("FLEET_BOT_TOKEN", "").strip()
    secret_key = env.get("FLEET_SECRET_KEY", "").strip()
    if not bot_token:
        raise ValueError("FLEET_BOT_TOKEN is not set")
    if not secret_key:
        raise ValueError("FLEET_SECRET_KEY is not set")
    db_path = env.get("FLEET_DB_PATH", "data/fleet.db").strip()
    if not db_path:
        # An empty path makes SQLite open a private temporary database that
        # is not even in WAL mode: the panel would start, look healthy and
        # lose every grant and audit row on restart.
        raise ValueError("FLEET_DB_PATH is empty")
    return Settings(
        bot_token=bot_token,
        bootstrap_telegram_id=env.get("FLEET_BOOTSTRAP_TELEGRAM_ID", "").strip(),
        secret_key=secret_key,
        db_path=db_path,
        base_url=env.get("FLEET_BASE_URL", "http://127.0.0.1:8080").rstrip("/"),
        session_max_age_sec=int(env.get("FLEET_SESSION_MAX_AGE", "1800")),
        bot_name=env.get("FLEET_BOT_NAME", "").strip(),
    )
```

`app/db.py`:

```python
import sqlite3
import threading
from pathlib import Path

SCHEMA = Path(__file__).with_name("schema.sql")


def connect(path) -> sqlite3.Connection:
    path = str(path)
    if path != ":memory:":
        Path(path).parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(path, check_same_thread=False)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute("PRAGMA foreign_keys=ON")
    return conn


def migrate(conn: sqlite3.Connection) -> None:
    conn.executescript(SCHEMA.read_text())
    conn.commit()


def database_path(conn) -> str | None:
    """The file a connection points at, or None for an in-memory database."""
    try:
        row = conn.execute("PRAGMA database_list").fetchone()
    except sqlite3.Error:
        return None
    if row is None:
        return None
    file = row[2] if len(row) > 2 else ""
    return file or None


class ThreadLocalConnection:
    """One connection per thread to the same database file.

    A single sqlite3 connection shared by several threads loses writes and
    lets one thread's commit() land another thread's uncommitted rows, so
    the application object hands every thread its own connection and
    forwards the calls to it.  Callers keep writing `app.state.db.execute(…)`.
    """

    def __init__(self, path):
        self._path = str(path)
        self._local = threading.local()

    def _conn(self) -> sqlite3.Connection:
        conn = getattr(self._local, "conn", None)
        if conn is None:
            conn = self._local.conn = connect(self._path)
        return conn

    def __getattr__(self, name):
        return getattr(self._conn(), name)
```

`app/main.py` — каркас приложения. Роутеры подключаются по мере появления: Task 10
добавляет `auth.router`, Task 12 — `agent_api.router`, Task 13 — `panel_api.router`,
Task 16 — `admin_api.router`; каждый вносит свою строку `app.include_router(...)`
в `create_app`. Так каркас поднимается уже на первом шаге, и ни одна задача не ждёт
модулей, которых ещё нет.

```python
from pathlib import Path

from fastapi import FastAPI
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates

from .config import Settings, load_settings
from .db import ThreadLocalConnection, database_path, migrate
from .hub import Hub

BASE_DIR = Path(__file__).parent
templates = Jinja2Templates(directory=str(BASE_DIR / "templates"))


def create_app(settings: Settings | None = None, db=None, hub: Hub | None = None) -> FastAPI:
    settings = settings if settings is not None else load_settings()
    app = FastAPI()
    app.state.settings = settings
    if db is None:
        app.state.db = ThreadLocalConnection(settings.db_path)
    else:
        # A connection handed in by a test must not be shared with the worker
        # threads that run the sync endpoints: the app opens its own
        # connections to the same file.  Committing first makes whatever the
        # caller has seeded visible to them.
        db.commit()
        path = database_path(db)
        app.state.db = ThreadLocalConnection(path) if path else db
    # Always, not only when the factory opened the database itself: a
    # caller-supplied connection used to arrive with no tables at all, and the
    # failure surfaced as "no such table" at the first query, not at startup.
    migrate(app.state.db)
    app.state.hub = hub if hub is not None else Hub()
    app.state.templates = templates
    app.mount("/static", StaticFiles(directory=str(BASE_DIR / "static")), name="static")
    return app
```

Модуля `app` на уровне файла нет намеренно: настройки читаются из окружения, и
импорт `app.main` в тестах не должен требовать `FLEET_BOT_TOKEN`. Запуск в
продакшене — `uvicorn app.main:create_app --factory`.

`app/hub.py` — шина команд между панелью и телефонами (потокобезопасные очереди
на устройство):

```python
import queue
import threading


class Hub:
    """The live link between the panel and the devices."""

    def __init__(self):
        self._lock = threading.Lock()
        self._commands: dict[str, queue.Queue] = {}
        self._results: dict[str, queue.Queue] = {}
        self._streams: set[tuple[str, str]] = set()

    def _q(self, store: dict, device_id: str) -> queue.Queue:
        with self._lock:
            if device_id not in store:
                store[device_id] = queue.Queue()
            return store[device_id]

    def queue_command(self, device_id: str, command: str, args: dict) -> None:
        self._q(self._commands, device_id).put({"command": command, "args": args})

    def take_command(self, device_id: str, timeout: float):
        try:
            return self._q(self._commands, device_id).get(timeout=timeout)
        except queue.Empty:
            return None

    def put_result(self, device_id: str, result: dict) -> None:
        self._q(self._results, device_id).put(result)

    def take_result(self, device_id: str):
        try:
            return self._q(self._results, device_id).get_nowait()
        except queue.Empty:
            return None

    def register_stream(self, device_id: str, channel: str) -> None:
        with self._lock:
            self._streams.add((device_id, channel))

    def unregister_stream(self, device_id: str, channel: str) -> None:
        with self._lock:
            self._streams.discard((device_id, channel))

    def has_stream(self, device_id: str, channel: str) -> bool:
        with self._lock:
            return (device_id, channel) in self._streams
```

`tests/conftest.py` — общие помощники для всех тестов панели:

```python
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app.config import Settings


def _settings(tmp_path) -> Settings:
    return Settings(
        bot_token="test-token",
        bootstrap_telegram_id="1",
        secret_key="test-secret",
        db_path=str(tmp_path / "fleet.db"),
        base_url="http://testserver",
        session_max_age_sec=1800,
        bot_name="fleet_test_bot",
    )


def _app(tmp_path):
    """An app on an empty database, plus the connection to look into."""
    from app.db import connect, migrate
    from app.hub import Hub
    from app.main import create_app

    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    return app, conn


def _session_for(app, user_id: int) -> str:
    """A signed session cookie for the given user."""
    # Imported here, not at module level: app.auth appears in Task 10, and
    # until then every test must still be able to import this file.
    from app.auth import serializer

    return serializer(app.state.settings.secret_key).dumps({"user_id": user_id})


def _agent(conn, user_id: int = 2, role: str = "agent") -> None:
    conn.execute(
        "INSERT OR REPLACE INTO users(id, display_name, role, created_at)"
        " VALUES(?, 'Agent', ?, 0)", (user_id, role))
    conn.commit()


def _device(conn, device_id: str = "gw-1", name: str = "Bandit-1001") -> None:
    conn.execute(
        "INSERT OR REPLACE INTO devices(id, name, secret_hash, model, app_version)"
        " VALUES(?, ?, 'hash', 'Pixel 4a', '1.4.29')", (device_id, name))
    conn.commit()
```

`pyproject.toml` — файл не закреплён, его содержимое пишет исполнитель: `requires-python = ">=3.12"`, зависимости времени выполнения и тестов, `testpaths = ["tests"]` и **упаковка данных** — `[tool.setuptools] packages = ["app"]` плюс `package-data` для `schema.sql`, `static/*` и `templates/*`. Без этого `pip install .` собирает колесо без `schema.sql`, и установленная панель падает на первом же `migrate()` — а спецификация разворачивает панель через Docker Compose.

`app/schema.sql`:

```sql
CREATE TABLE IF NOT EXISTS users (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    display_name TEXT NOT NULL,
    role         TEXT NOT NULL DEFAULT 'agent',   -- 'admin' | 'agent'
    created_at   INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS telegram_identities (
    telegram_id   TEXT PRIMARY KEY,
    user_id       INTEGER REFERENCES users(id) ON DELETE SET NULL,
    username      TEXT NOT NULL DEFAULT '',
    display_name  TEXT NOT NULL DEFAULT '',
    linked_at     INTEGER,
    pending_since INTEGER
);

CREATE TABLE IF NOT EXISTS devices (
    id             TEXT PRIMARY KEY,
    name           TEXT NOT NULL,
    secret_hash    TEXT NOT NULL,
    model          TEXT NOT NULL DEFAULT '',
    os_version     TEXT NOT NULL DEFAULT '',
    app_version    TEXT NOT NULL DEFAULT '',
    paired_at      INTEGER,
    last_seen_ms   INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS device_grants (
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    device_id  TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    granted_at INTEGER NOT NULL,
    granted_by INTEGER REFERENCES users(id) ON DELETE SET NULL,
    PRIMARY KEY (user_id, device_id)
);

CREATE TABLE IF NOT EXISTS user_capabilities (
    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    capability TEXT NOT NULL,
    allowed   INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (user_id, capability)
);

CREATE TABLE IF NOT EXISTS pairing_codes (
    code       TEXT PRIMARY KEY,
    device_id  TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    used_at    INTEGER
);

CREATE TABLE IF NOT EXISTS device_status (
    device_id     TEXT PRIMARY KEY REFERENCES devices(id) ON DELETE CASCADE,
    payload       TEXT NOT NULL,
    collected_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_log (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    at_ms      INTEGER NOT NULL,
    user_id    INTEGER REFERENCES users(id) ON DELETE SET NULL,
    telegram_id TEXT NOT NULL DEFAULT '',
    action     TEXT NOT NULL,
    device_id  TEXT NOT NULL DEFAULT '',
    detail     TEXT NOT NULL DEFAULT ''
);
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `python3 -m pytest tests -v`
Expected: 7 passed.

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git init && git add . && git commit -m "feat: каркас панели — конфигурация и схема базы"
```

---

### Task 10: Вход через Telegram и привязка аккаунтов

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/app/auth.py`
- Create: `~/Desktop/Minimax/fleet-console/app/templates/login.html`
- Modify: `~/Desktop/Minimax/fleet-console/app/main.py` (подключить `auth.router`)
- Modify: `~/Desktop/Minimax/fleet-console/pyproject.toml` (добавить `python-multipart`)
- Test: `~/Desktop/Minimax/fleet-console/tests/test_auth.py`

**Зависимость:** `POST /auth/telegram` читает тело через `await request.form()`, а Starlette 1.10 проверяет `parse_options_header is not None` **до** разбора `Content-Type` — без пакета `python-multipart` вызов падает `AssertionError` даже на `application/x-www-form-urlencoded`, который присылает виджет Telegram. Поэтому `python-multipart` входит в зависимости времени выполнения панели и должен быть объявлен в `pyproject.toml` (иначе установка в Docker на Task 17 даст панель, падающую на каждом входе). Ограничение «без новых рантайм-зависимостей» относится к приложению на Kotlin, не к панели.

**Interfaces:**
- Consumes: `app.config.Settings`, `app.db`.
- Produces:
  - `auth.verify_telegram_hash(bot_token: str, fields: dict) -> bool` — HMAC-SHA256 от отсортированных полей. **Ключ HMAC — `SHA256(bot_token)`, а не сам токен**: так требует Telegram ([login-legacy](https://core.telegram.org/widgets/login-legacy): `secret_key = SHA256(<bot_token>)`). Сырой токен в качестве ключа даёт подпись, которую виджет никогда не пришлёт, и вход не работает вовсе.
  - `auth.find_or_create_user(conn, telegram_id, username, display_name, bootstrap_id) -> (user_id, is_admin)` — если `telegram_id == bootstrap_id`, это админ; **если `bootstrap_id` пуст, админом становится первый вошедший** (спецификация 8.1: «Первый вход, если в `.env` не задан `BOOTSTRAP_TELEGRAM_ID`, становится админом»); иначе ищет привязку; иначе создаёт запись «ожидает привязки» и возвращает `user_id=None`. `is_admin` — это роль возвращённого пользователя, тот же признак, который читает `permissions.is_admin`: все Telegram-аккаунты, привязанные к админу, тоже админы (спецификация 8.2).
  - `auth.link_identity(conn, telegram_id, user_id)` — привязывает Telegram к агенту (upsert: строки может ещё не быть).
  - `auth.session_cookie(response, user_id, settings)` / `auth.current_user(request)` — сессия в подписанной cookie.
  - `auth.router` — `GET /login` (страница входа), `POST /auth/telegram` (проверка подписи Telegram, вход, редирект на `/`; если аккаунт ещё не привязан — редирект обратно на `/login?pending=1`).

**Исправление (добавлено 17.12.2026 — найдено при проверке Task 17, до развёртывания):**

Виджет Telegram при атрибуте `data-auth-url` делает переход
`location.href = <auth-url>?<поля>`, то есть **GET с параметрами в query
string**: это видно в исходнике `https://telegram.org/js/telegram-widget.js`
(`onAuthUser` собирает `authUrl` и присваивает его `location.href`). Маршрут
`POST /auth/telegram` на такой запрос отвечает `405 Method Not Allowed`
(проверено на собранном приложении: `GET /auth/telegram?id=42&hash=…` → 405,
`Allow: POST`). **Вход в панель не работает вовсе.** Тесты Task 10 этого не
ловили: они сами отправляют POST-форму, а настоящий виджет с настоящим ботом
не запускался ни разу.

Что сделать:

1. `app/templates/login.html`: убрать `data-auth-url="/auth/telegram"`,
   поставить `data-onauth="onTelegramAuth(user)"` (форма из документации
   виджета: https://core.telegram.org/widgets/login-legacy) и определить
   функцию `onTelegramAuth(user)`, которая создаёт скрытую форму
   `method="post" action="/auth/telegram"` ровно из полей объекта `user`
   (каждое поле — свой `<input type="hidden">`) и отправляет её. Ответ 303
   браузер проходит сам, `fetch` и разбор ответа не нужны. Форма
   прикрепляется к `document.body`, а если его ещё нет — к
   `document.documentElement`: тег виджета стоит в `<head>` как
   `<script async>`, поэтому при возврате по `tgAuthResult` функция может
   быть вызвана до появления `<body>`, и `document.body.appendChild` на
   `null` бросил бы `TypeError` — вход молча не сработал бы.
2. **Ни одного лишнего поля в форме.** Подпись считается по всем полям, кроме
   `hash`, поэтому любое добавленное поле (в том числе CSRF-токен и кнопка с
   `name`) ломает подпись. Значения отправляются как есть.
3. Маршрут `POST /auth/telegram` и существующие тесты маршрута **не
   меняются**. Подпись остаётся в теле POST и не попадает ни в журнал
   доступа Caddy, ни в историю браузера — в отличие от GET с параметрами,
   где она лежала бы в поле `uri` постоянно.
4. Новые тесты в `tests/test_auth.py`:
   - страница `/login` содержит `data-onauth=` и **не** содержит
     `data-auth-url`;
   - `GET /auth/telegram?id=42&hash=…` отвечает 405 — контракт «страница
     доставляет данные POST-ом» зафиксирован, чтобы его не «починили»
     добавлением GET-маршрута, который вернёт подпись в журнал.
5. Коммит:

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/templates/login.html tests/test_auth.py
git commit -m "fix: вход через Telegram — виджет отдаёт данные POST-ом"
```

**Раунд правок 1 (добавлен 17.12.2026 — по итогам ревью):**

`app/templates/login.html` — `document.body.appendChild(form)` падает с
`TypeError`, если виджет вызвал функцию до появления `<body>`: тег виджета
стоит в `<head>` как `<script async>`, а при возврате по `tgAuthResult` вызов
синхронный, и `document.body` в этот момент может быть `null`. Форма не
создаётся и не отправляется — вход молча не происходит, тот же класс дефекта,
который эта правка чинит. Прикрепить форму к `document.body`, а если его ещё
нет — к `document.documentElement`. Больше ничего не трогать: маршрут, тесты и
остальные файлы остаются как есть.

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/templates/login.html
git commit -m "fix: вход — форма не падает, если body ещё не создан"
```

- [ ] **Step 1: Написать падающий тест**

```python
import hashlib
import hmac

from fastapi.testclient import TestClient

from app import auth
from conftest import _app


def telegram_fields(bot_token: str, telegram_id: str = "42"):
    fields = {
        "id": telegram_id,
        "first_name": "Иван",
        "username": "ivan",
        "auth_date": "1700000000",
    }
    data = "\n".join(f"{k}={fields[k]}" for k in sorted(fields))
    # The widget signs with SHA256(bot_token) as the key, not the token itself.
    secret_key = hashlib.sha256(bot_token.encode()).digest()
    fields["hash"] = hmac.new(secret_key, data.encode(), hashlib.sha256).hexdigest()
    return fields


def test_a_telegram_signature_is_accepted():
    fields = telegram_fields("token")
    assert auth.verify_telegram_hash("token", fields)


def test_a_wrong_signature_is_refused():
    fields = telegram_fields("token")
    fields["hash"] = "0" * 64
    assert not auth.verify_telegram_hash("token", fields)


def test_changed_fields_break_the_signature():
    fields = telegram_fields("token")
    fields["first_name"] = "Пётр"
    assert not auth.verify_telegram_hash("token", fields)


def test_a_signature_made_with_the_raw_token_is_refused():
    # Telegram never signs this way; accepting it would mean accepting a
    # signature an attacker can forge from the token alone.
    fields = telegram_fields("token")
    fields["hash"] = hmac.new(
        b"token", "\n".join(f"{k}={fields[k]}" for k in sorted(
            k for k in fields if k != "hash")).encode(), hashlib.sha256).hexdigest()
    assert not auth.verify_telegram_hash("token", fields)


def test_the_bootstrap_account_is_the_admin(tmp_path):
    conn = auth.test_connection(tmp_path)
    user_id, is_admin = auth.find_or_create_user(
        conn, "777", "boss", "Boss", bootstrap_id="777")
    assert is_admin
    assert user_id is not None


def test_an_unlinked_account_waits_for_the_administrator(tmp_path):
    conn = auth.test_connection(tmp_path)
    user_id, is_admin = auth.find_or_create_user(
        conn, "778", "guest", "Guest", bootstrap_id="777")
    assert not is_admin
    assert user_id is None


def test_two_telegram_accounts_can_belong_to_one_agent(tmp_path):
    conn = auth.test_connection(tmp_path)
    owner_id, _ = auth.find_or_create_user(conn, "1", "a", "A", bootstrap_id="1")
    auth.link_identity(conn, "2", owner_id)
    second_id, is_admin = auth.find_or_create_user(conn, "2", "b", "B", bootstrap_id="1")
    assert second_id == owner_id
    # One user, one role: a second Telegram account linked to an administrator
    # is an administrator too (spec 8.2).
    assert is_admin


def test_the_first_login_is_the_admin_when_no_bootstrap_id_is_set(tmp_path):
    conn = auth.test_connection(tmp_path)
    user_id, is_admin = auth.find_or_create_user(conn, "5", "first", "First")
    assert is_admin
    assert user_id is not None
    second_id, second_is_admin = auth.find_or_create_user(
        conn, "6", "second", "Second")
    assert second_id is None
    assert not second_is_admin


def test_a_pending_row_does_not_block_the_bootstrap_account(tmp_path):
    conn = auth.test_connection(tmp_path)
    # An administrator already exists, so this account only waits.
    auth.find_or_create_user(conn, "1", "boss", "Boss", bootstrap_id="1")
    pending_id, _ = auth.find_or_create_user(conn, "9", "late", "Late", bootstrap_id="1")
    assert pending_id is None
    # The operator now points FLEET_BOOTSTRAP_TELEGRAM_ID at that same account.
    user_id, is_admin = auth.find_or_create_user(
        conn, "9", "late", "Late", bootstrap_id="9")
    assert is_admin
    assert user_id is not None


def test_the_login_endpoint_refuses_a_bad_signature(tmp_path):
    app, conn = _app(tmp_path)
    client = TestClient(app)
    response = client.post("/auth/telegram", data={"id": "42", "hash": "0" * 64})
    assert response.status_code == 400


def test_an_unlinked_account_comes_back_to_the_login_page(tmp_path):
    app, conn = _app(tmp_path)
    client = TestClient(app)
    fields = telegram_fields(app.state.settings.bot_token, telegram_id="778")
    response = client.post("/auth/telegram", data=fields, follow_redirects=False)
    assert response.status_code == 303
    assert "/login?pending=1" in response.headers["location"]
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `python3 -m pytest tests/test_auth.py -v`
Expected: FAILED — `ImportError: cannot import name 'auth' from 'app'` (тест делает `from app import auth`, а модуля ещё нет).

- [ ] **Step 3: Реализовать**

`app/auth.py`:

```python
import hashlib
import hmac
import logging
import time

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import RedirectResponse
from itsdangerous import URLSafeTimedSerializer

from .config import Settings
from .db import connect, migrate

router = APIRouter()
log = logging.getLogger(__name__)


def verify_telegram_hash(bot_token: str, fields: dict) -> bool:
    """The signature Telegram puts into the login widget payload.

    The HMAC key is SHA256(bot_token), not the token itself — see
    https://core.telegram.org/widgets/login-legacy
    """
    given = fields.get("hash", "")
    if not given:
        return False
    check = {k: v for k, v in fields.items() if k != "hash"}
    data = "\n".join(f"{k}={check[k]}" for k in sorted(check))
    secret_key = hashlib.sha256(bot_token.encode()).digest()
    expected = hmac.new(secret_key, data.encode(), hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, given)


def test_connection(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    return conn


def _any_admin(conn) -> bool:
    return conn.execute(
        "SELECT 1 FROM users WHERE role = 'admin' LIMIT 1").fetchone() is not None


def find_or_create_user(conn, telegram_id: str, username: str,
                        display_name: str, bootstrap_id: str = ""):
    """Return (user_id, is_admin); user_id is None while nobody has linked it.

    `is_admin` is the role of the returned user — the same thing
    `permissions.is_admin` reads, so every Telegram account linked to an
    administrator is an administrator too (spec 8.2).
    """
    row = conn.execute(
        "SELECT user_id FROM telegram_identities WHERE telegram_id = ?",
        (telegram_id,)).fetchone()
    if row and row["user_id"]:
        user = conn.execute(
            "SELECT role FROM users WHERE id = ?", (row["user_id"],)).fetchone()
        return row["user_id"], bool(user and user["role"] == "admin")

    now = int(time.time() * 1000)
    # Spec 8.1: the configured bootstrap account is the administrator; with
    # none configured, the first account to log in becomes one.
    becomes_admin = ((telegram_id == bootstrap_id) if bootstrap_id
                     else not _any_admin(conn))
    if becomes_admin:
        cur = conn.execute(
            "INSERT INTO users(display_name, role, created_at) VALUES(?, 'admin', ?)",
            (display_name or username or telegram_id, now))
        user_id = cur.lastrowid
        try:
            conn.execute(
                "INSERT INTO telegram_identities(telegram_id, user_id, username,"
                " display_name, linked_at, pending_since) VALUES(?,?,?,?,?,NULL)"
                " ON CONFLICT(telegram_id) DO UPDATE SET user_id = excluded.user_id,"
                " username = excluded.username, display_name = excluded.display_name,"
                " linked_at = excluded.linked_at, pending_since = NULL",
                (telegram_id, user_id, username, display_name, now))
            conn.commit()
        except Exception:
            # A half-written administrator keeps a write transaction open, and
            # every other writer in the panel then fails with `database is
            # locked` about five seconds later.
            conn.rollback()
            raise
        if not bootstrap_id:
            log.warning("FLEET_BOOTSTRAP_TELEGRAM_ID is not set: telegram id %s "
                        "became the first administrator", telegram_id)
        return user_id, True

    conn.execute(
        "INSERT INTO telegram_identities(telegram_id, user_id, username,"
        " display_name, linked_at, pending_since)"
        " VALUES(?, NULL, ?, ?, NULL, ?)"
        " ON CONFLICT(telegram_id) DO UPDATE SET username=excluded.username,"
        " display_name=excluded.display_name, pending_since=excluded.pending_since",
        (telegram_id, username, display_name, now))
    conn.commit()
    return None, False


def link_identity(conn, telegram_id: str, user_id: int) -> None:
    """Attach a Telegram account to an agent.  The row may not exist yet."""
    conn.execute(
        "INSERT INTO telegram_identities(telegram_id, user_id, linked_at)"
        " VALUES(?, ?, ?)"
        " ON CONFLICT(telegram_id) DO UPDATE SET user_id = excluded.user_id,"
        " linked_at = excluded.linked_at",
        (telegram_id, user_id, int(time.time() * 1000)))
    conn.commit()


def serializer(secret_key: str) -> URLSafeTimedSerializer:
    return URLSafeTimedSerializer(secret_key, salt="fleet-session")


def session_cookie(response, user_id: int, settings: Settings) -> None:
    """Put a signed session into the response."""
    token = serializer(settings.secret_key).dumps({"user_id": user_id})
    response.set_cookie(
        "fleet-session", token,
        max_age=settings.session_max_age_sec,
        httponly=True,
        samesite="lax",
        secure=settings.base_url.startswith("https"),
    )


def current_user(request: Request):
    """The signed-in user row, or None."""
    raw = request.cookies.get("fleet-session")
    if not raw:
        return None
    settings = request.app.state.settings
    try:
        data = serializer(settings.secret_key).loads(
            raw, max_age=settings.session_max_age_sec)
    except Exception:
        return None
    user_id = data.get("user_id")
    if user_id is None:
        return None
    return request.app.state.db.execute(
        "SELECT id, display_name, role FROM users WHERE id = ?",
        (user_id,)).fetchone()


@router.get("/login")
def login_page(request: Request):
    return request.app.state.templates.TemplateResponse(
        request=request, name="login.html", context={})


@router.post("/auth/telegram")
async def auth_telegram(request: Request):
    """Check the signature Telegram puts into the login widget, then sign in."""
    form = await request.form()
    fields = {k: str(v) for k, v in form.items()}
    settings = request.app.state.settings
    if not verify_telegram_hash(settings.bot_token, fields):
        raise HTTPException(status_code=400, detail="bad signature")
    user_id, _ = find_or_create_user(
        request.app.state.db,
        fields.get("id", ""),
        fields.get("username", ""),
        fields.get("first_name", ""),
        bootstrap_id=settings.bootstrap_telegram_id,
    )
    if user_id is None:
        # Nobody has linked this Telegram yet: the administrator has to do it.
        return RedirectResponse("/login?pending=1", status_code=303)
    response = RedirectResponse("/", status_code=303)
    session_cookie(response, user_id, settings)
    return response
```

`app/templates/login.html` — страница с виджетом Telegram:

```html
<!doctype html>
<html lang="ru">
<head>
  <meta charset="utf-8">
  <title>Панель парка — вход</title>
  <script async src="https://telegram.org/js/telegram-widget.js?22"
          data-telegram-login="{{ request.app.state.settings.bot_name }}"
          data-size="large"
          data-auth-url="/auth/telegram"
          data-request-access="write"></script>
</head>
<body>
  <h1>Панель парка шлюзов</h1>
  {% if request.query_params.get('pending') %}
  <p>Этот Telegram ещё не привязан ни к одному агенту. Попросите администратора
     привязать его в разделе «Админка».</p>
  {% else %}
  <p>Войдите через Telegram.</p>
  {% endif %}
</body>
</html>
```

- [ ] **Step 4: Подключить роутер и убедиться, что тест проходит**

В `app/main.py`, в `create_app`:

```python
    from . import auth
    app.include_router(auth.router)
```

Run: `python3 -m pytest tests/test_auth.py -v`
Expected: 11 passed.

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/auth.py app/templates/login.html app/main.py pyproject.toml tests/test_auth.py
git commit -m "feat: вход через Telegram и привязка аккаунтов"
```

---

### Task 11: Права: линии и функции

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/app/permissions.py`
- Test: `~/Desktop/Minimax/fleet-console/tests/test_permissions.py`

**Interfaces:**
- Produces:
  ```python
  CAPABILITIES = ("view", "call_log", "sms_read", "sms_send", "listen",
                  "ussd", "remote_screen", "manage")
  DEFAULT_AGENT_CAPABILITIES = ("view", "call_log", "sms_read", "sms_send", "listen")

  def may(conn, user_id: int, device_id: str, capability: str) -> bool
  def visible_devices(conn, user_id: int) -> list[str]
  def set_capability(conn, user_id: int, capability: str, allowed: bool) -> None
  def set_grant(conn, user_id: int, device_id: str, granted_by: int | None) -> None
  ```
  Админ (`role == 'admin'`) может всё, без исключений.

- [ ] **Step 1: Написать падающий тест**

```python
from app import permissions
from app.db import connect, migrate


def conn_with_admin(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    conn.execute("INSERT INTO users(id, display_name, role, created_at)"
                 " VALUES(1, 'Boss', 'admin', 0)")
    conn.execute("INSERT INTO users(id, display_name, role, created_at)"
                 " VALUES(2, 'Agent', 'agent', 0)")
    conn.execute("INSERT INTO devices(id, name, secret_hash)"
                 " VALUES('gw-1', 'Line 1', 'x')")
    conn.execute("INSERT INTO devices(id, name, secret_hash)"
                 " VALUES('gw-2', 'Line 2', 'y')")
    conn.commit()
    return conn


def test_an_admin_may_do_everything(tmp_path):
    conn = conn_with_admin(tmp_path)
    assert permissions.may(conn, 1, "gw-1", "ussd")
    assert permissions.may(conn, 1, "gw-2", "remote_screen")
    assert permissions.may(conn, 1, "gw-2", "manage")


def test_an_agent_may_not_use_the_admin_functions(tmp_path):
    conn = conn_with_admin(tmp_path)
    assert not permissions.may(conn, 2, "gw-1", "ussd")
    assert not permissions.may(conn, 2, "gw-1", "remote_screen")


def test_an_admin_only_function_stays_refused_even_when_granted(tmp_path):
    conn = conn_with_admin(tmp_path)
    permissions.set_grant(conn, 2, "gw-1", 1)
    permissions.set_capability(conn, 2, "ussd", True)
    assert not permissions.may(conn, 2, "gw-1", "ussd")


def test_an_agent_needs_the_line_granted(tmp_path):
    conn = conn_with_admin(tmp_path)
    permissions.set_grant(conn, 2, "gw-1", 1)
    permissions.set_capability(conn, 2, "listen", True)
    assert permissions.may(conn, 2, "gw-1", "listen")
    assert not permissions.may(conn, 2, "gw-2", "listen")


def test_a_capability_can_be_taken_back(tmp_path):
    conn = conn_with_admin(tmp_path)
    permissions.set_grant(conn, 2, "gw-1", 1)
    permissions.set_capability(conn, 2, "listen", True)
    permissions.set_capability(conn, 2, "listen", False)
    assert not permissions.may(conn, 2, "gw-1", "listen")


def test_the_visible_lines_are_the_granted_ones(tmp_path):
    conn = conn_with_admin(tmp_path)
    permissions.set_grant(conn, 2, "gw-1", 1)
    assert permissions.visible_devices(conn, 2) == ["gw-1"]
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `python3 -m pytest tests/test_permissions.py -v`
Expected: FAILED — `ImportError: cannot import name 'permissions' from 'app'` (тест делает `from app import permissions`, а модуля ещё нет).

- [ ] **Step 3: Реализовать**

```python
CAPABILITIES = ("view", "call_log", "sms_read", "sms_send", "listen",
                "ussd", "remote_screen", "manage")

DEFAULT_AGENT_CAPABILITIES = ("view", "call_log", "sms_read", "sms_send", "listen")

ADMIN_ONLY = ("ussd", "remote_screen", "manage")


def is_admin(conn, user_id: int) -> bool:
    row = conn.execute("SELECT role FROM users WHERE id = ?", (user_id,)).fetchone()
    return bool(row and row["role"] == "admin")


def has_line(conn, user_id: int, device_id: str) -> bool:
    row = conn.execute(
        "SELECT 1 FROM device_grants WHERE user_id = ? AND device_id = ?",
        (user_id, device_id)).fetchone()
    return row is not None


def has_capability(conn, user_id: int, capability: str) -> bool:
    row = conn.execute(
        "SELECT allowed FROM user_capabilities WHERE user_id = ? AND capability = ?",
        (user_id, capability)).fetchone()
    if row is None:
        return capability in DEFAULT_AGENT_CAPABILITIES
    return bool(row["allowed"])


def may(conn, user_id: int, device_id: str, capability: str) -> bool:
    if capability not in CAPABILITIES:
        return False
    if is_admin(conn, user_id):
        return True
    if capability in ADMIN_ONLY:
        # USSD, the remote screen and access management are the
        # administrator's alone, whatever the capability table says.
        return False
    if not has_line(conn, user_id, device_id):
        return False
    return has_capability(conn, user_id, capability)


def visible_devices(conn, user_id: int) -> list[str]:
    if is_admin(conn, user_id):
        return [r["id"] for r in conn.execute("SELECT id FROM devices ORDER BY name")]
    return [r["device_id"] for r in conn.execute(
        "SELECT device_id FROM device_grants WHERE user_id = ? ORDER BY device_id",
        (user_id,))]


def set_capability(conn, user_id: int, capability: str, allowed: bool) -> None:
    if capability not in CAPABILITIES:
        raise ValueError(f"unknown capability {capability}")
    conn.execute(
        "INSERT INTO user_capabilities(user_id, capability, allowed)"
        " VALUES(?,?,?) ON CONFLICT(user_id, capability)"
        " DO UPDATE SET allowed = excluded.allowed",
        (user_id, capability, 1 if allowed else 0))
    conn.commit()


def set_grant(conn, user_id: int, device_id: str, granted_by) -> None:
    conn.execute(
        "INSERT INTO device_grants(user_id, device_id, granted_at, granted_by)"
        " VALUES(?,?,strftime('%s','now')*1000,?)"
        " ON CONFLICT(user_id, device_id) DO UPDATE SET granted_at = excluded.granted_at",
        (user_id, device_id, granted_by))
    conn.commit()


def revoke_grant(conn, user_id: int, device_id: str) -> None:
    conn.execute(
        "DELETE FROM device_grants WHERE user_id = ? AND device_id = ?",
        (user_id, device_id))
    conn.commit()
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `python3 -m pytest tests/test_permissions.py -v`
Expected: 6 passed.

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/permissions.py tests/test_permissions.py
git commit -m "feat: права — линии и функции по каждому агенту"
```

---

### Task 12: API агента и шина команд

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/app/agent_api.py`
- Modify: `~/Desktop/Minimax/fleet-console/app/main.py` (подключить `agent_api.router`)
- Modify: `~/Desktop/Minimax/fleet-console/app/hub.py` (эксклюзивность long-poll, предел очереди результатов)
- Test: `~/Desktop/Minimax/fleet-console/tests/test_agent_api.py`

**Interfaces:**
- Consumes: `app.hub.Hub` (создан в Task 9), `app.db`.
- Produces (префикс `/agent`):
  - `POST /agent/pair` — код привязки + секрет устройства; панель отвечает
    `device_id` той линии, к которой относится код.
  - `POST /agent/hello` — проверка секрета, обновление модели и версий. Имя
    линии не меняет: его задал администратор, и телефон не может его
    перезаписать.
  - `POST /agent/status` — телеметрия, сохраняется в `device_status`.
  - `GET /agent/poll?timeout=N` — long-poll за командой; если команды нет — пустой
    ответ `204` (телефон тогда просто ждёт дальше).
  - `POST /agent/result` — результат команды.
  - `GET /agent/stream?channel=audio|screen` — байтовый поток (заглушка в этапе 1).

  Устройство опознаётся по своему секрету: `Authorization: Bearer <secret>`,
  панель ищет `sha256(secret)` в `devices.secret_hash`. Отдельного `device_id` в
  заголовке не нужно — он приходит в теле ответа на `/agent/pair`. Схема
  `Bearer` регистронезависима (RFC 7235).

  Четыре правила, которые делают модуль безопасным для публичного VPS, — все
  четыре проверены замерами, а не рассуждением:

  1. **Ни одного блокирующего вызова на цикле событий.** `pair`, `hello`,
     `status`, `result` и `stream` — `async def` (им нужно прочитать тело), но
     вся работа с SQLite вынесена в синхронные функции и вызывается через
     `asyncio.to_thread`. Замер до правки: при удержанной пишущей блокировке
     `POST /agent/status` блокировал **весь** цикл на 5,54 с и отвечал 500, а
     `GET /login` отвечал с задержкой 5,84 с. `poll` остаётся синхронным `def`
     — он и так выполняется в рабочем потоке.
  2. **Один long-poll на устройство.** `hub.acquire_poll()` не блокирует: если
     слот занят, `poll` сразу отвечает `204`. Замер до правки: 45 параллельных
     `poll?timeout=10` с одного секрета задерживали `/login` на 9,02 с (пул
     anyio — 40 потоков). После правки `/login` отвечает за 0,00 с, в полёте
     остаётся один опрос.
  3. **Таймаут опроса конечен и неотрицателен.** `min(float(raw), 60)` давал
     `nan` для `timeout=nan`, а `queue.get(timeout=nan)` не истекает никогда:
     40 таких опросов с одного секрета парковали все 40 потоков, `/login`
     переставал отвечать, и даже завершение процесса зависало. Теперь
     нечисловое, нефинитное и отрицательное значения дают 400.
  4. **Привязка отвечает одинаково на любую неудачу** и не расходует код: по
     разнице «bad or expired code» / «bad secret» анонимный вызывающий узнавал,
     жив ли код, не сжигая его, и мог перебрать шестизначное пространство.
     Теперь любой отказ — `400 {"detail": "pairing refused"}`, а `used_at`
     пишется только при успехе.

  Тело любого запроса обязано быть JSON-объектом: не-JSON, пустое тело, строка
  и массив отвечают 400, а не 500 — в том числе до аутентификации на
  `/agent/pair`. `/agent/hello` не переименовывает линию: её назвал
  администратор, а телефон сообщает только модель, версию ОС и версию
  приложения, и отсутствующий ключ не затирает колонку.

- [ ] **Step 1: Написать падающий тест**

```python
import hashlib
import time

from fastapi.testclient import TestClient

from app.main import create_app
from app.db import connect, migrate
from app.hub import Hub
from conftest import _settings

AUTH = {"Authorization": "Bearer s3cret"}


def make_client(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    return app, conn


def _seeded(tmp_path):
    """A client and one line whose secret is «s3cret»."""
    app, conn = make_client(tmp_path)
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','Line',?)",
                 (hashlib.sha256(b"s3cret").hexdigest(),))
    conn.commit()
    return app, conn, TestClient(app)


def test_a_device_pairs_with_a_code(tmp_path):
    app, conn = make_client(tmp_path)
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','Line','x')")
    conn.execute("INSERT INTO pairing_codes(code, device_id, created_at, expires_at)"
                 " VALUES('123456','gw-1',0,9999999999999)")
    conn.commit()
    client = TestClient(app)
    # The phone does not send a device id: the panel owns the line identity.
    # The secret is the 32 hex characters the agent generates (128 bits), and
    # expires_at is milliseconds — far enough ahead to outlive this test.
    response = client.post("/agent/pair", json={
        "code": "123456", "device_secret": "a1b2c3d4e5f60718293a4b5c6d7e8f90",
        "name": "Bandit-1001", "model": "Pixel 4a", "os": "13",
        "app_version": "1.4.29"})
    assert response.status_code == 200
    assert response.json()["device_id"] == "gw-1"


def test_a_wrong_code_is_refused(tmp_path):
    app, conn = make_client(tmp_path)
    client = TestClient(app)
    response = client.post("/agent/pair", json={
        "code": "000000", "device_secret": "s"})
    assert response.status_code == 400


def test_the_status_needs_the_secret(tmp_path):
    app, conn = make_client(tmp_path)
    client = TestClient(app)
    assert client.post("/agent/status", json={"battery": 50}).status_code == 401


def test_a_queued_command_is_handed_over(tmp_path):
    app, conn = make_client(tmp_path)
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','Line',?)",
                 (hashlib.sha256(b"s3cret").hexdigest(),))
    conn.commit()
    app.state.hub.queue_command("gw-1", "listen_start", {})
    client = TestClient(app)
    response = client.get("/agent/poll?timeout=1",
                           headers={"Authorization": "Bearer s3cret"})
    assert response.status_code == 200
    assert response.json()["command"] == "listen_start"


def test_the_status_is_stored(tmp_path):
    app, conn = make_client(tmp_path)
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','Line',?)",
                 (hashlib.sha256(b"s3cret").hexdigest(),))
    conn.commit()
    client = TestClient(app)
    response = client.post("/agent/status", json={"battery": 50},
                            headers={"Authorization": "Bearer s3cret"})
    assert response.status_code == 200
    row = conn.execute("SELECT payload FROM device_status WHERE device_id = 'gw-1'"
                       ).fetchone()
    assert row is not None
    assert "50" in row["payload"]


def test_pairing_stores_what_the_phone_reports_about_itself(tmp_path):
    app, conn = make_client(tmp_path)
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','Line','x')")
    conn.execute("INSERT INTO pairing_codes(code, device_id, created_at, expires_at)"
                 " VALUES('123456','gw-1',0,9999999999999)")
    conn.commit()
    client = TestClient(app)
    response = client.post("/agent/pair", json={
        "code": "123456", "device_secret": "a1b2c3d4e5f60718293a4b5c6d7e8f90",
        "name": "Bandit-1001", "model": "Pixel 4a", "os": "13",
        "app_version": "1.4.29"})
    assert response.status_code == 200
    row = conn.execute("SELECT name, model, os_version, app_version FROM devices"
                       " WHERE id = 'gw-1'").fetchone()
    assert row["model"] == "Pixel 4a"
    assert row["os_version"] == "13"
    assert row["app_version"] == "1.4.29"
    # The administrator named the line; the phone does not rename it.
    assert row["name"] == "Line"


def test_a_malformed_poll_timeout_is_refused(tmp_path):
    app, conn = make_client(tmp_path)
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','Line',?)",
                 (hashlib.sha256(b"s3cret").hexdigest(),))
    conn.commit()
    client = TestClient(app)
    response = client.get("/agent/poll?timeout=abc",
                           headers={"Authorization": "Bearer s3cret"})
    assert response.status_code == 400


def test_a_non_finite_poll_timeout_is_refused(tmp_path):
    app, conn, client = _seeded(tmp_path)
    for raw in ("nan", "inf", "-inf"):
        # A command is already waiting, so a broken parse answers at once
        # instead of hanging this test: the old code returned 200 here, the
        # fixed code refuses before it ever reaches the queue.
        app.state.hub.queue_command("gw-1", "listen_start", {})
        response = client.get(f"/agent/poll?timeout={raw}", headers=AUTH)
        assert response.status_code == 400, raw


def test_a_negative_poll_timeout_is_refused(tmp_path):
    app, conn, client = _seeded(tmp_path)
    for raw in ("-1", "-0.5"):
        response = client.get(f"/agent/poll?timeout={raw}", headers=AUTH)
        assert response.status_code == 400, raw


def test_a_second_poll_for_one_device_does_not_wait(tmp_path):
    app, conn, client = _seeded(tmp_path)
    app.state.hub.queue_command("gw-1", "listen_start", {})
    assert app.state.hub.acquire_poll("gw-1") is True    # someone is waiting
    started = time.monotonic()
    response = client.get("/agent/poll?timeout=5", headers=AUTH)
    waited = time.monotonic() - started
    app.state.hub.release_poll("gw-1")
    assert response.status_code == 204
    assert waited < 2, f"the second poll waited {waited:.1f} s for the slot"
    # The refused poll must not have taken the command: it is still queued.
    again = client.get("/agent/poll?timeout=1", headers=AUTH)
    assert again.status_code == 200
    assert again.json()["command"] == "listen_start"


def test_a_live_code_and_a_dead_code_look_the_same(tmp_path):
    app, conn = make_client(tmp_path)
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','Line','x')")
    conn.execute("INSERT INTO pairing_codes(code, device_id, created_at, expires_at)"
                 " VALUES('123456','gw-1',0,9999999999999)")
    conn.commit()
    client = TestClient(app)
    dead = client.post("/agent/pair", json={
        "code": "000000", "device_secret": "a1b2c3d4e5f60718293a4b5c6d7e8f90"})
    live = client.post("/agent/pair", json={"code": "123456", "device_secret": "short"})
    assert dead.status_code == live.status_code == 400
    assert dead.json() == live.json()
    # The refused probe must not burn the code: the real phone can still pair.
    good = client.post("/agent/pair", json={
        "code": "123456", "device_secret": "a1b2c3d4e5f60718293a4b5c6d7e8f90",
        "model": "Pixel 4a", "os": "13", "app_version": "1.4.29"})
    assert good.status_code == 200
    assert good.json()["device_id"] == "gw-1"


def test_a_body_that_is_not_an_object_is_refused(tmp_path):
    app, conn, client = _seeded(tmp_path)
    # Pairing has no secret yet, so a malformed body must still answer 400.
    assert client.post("/agent/pair", content=b"not json").status_code == 400
    assert client.post("/agent/status", content=b"", headers=AUTH).status_code == 400
    assert client.post("/agent/status", json=["a", "list"],
                       headers=AUTH).status_code == 400
    assert client.post("/agent/status", json="a string",
                       headers=AUTH).status_code == 400


def test_the_stream_needs_the_secret(tmp_path):
    app, conn, client = _seeded(tmp_path)
    assert client.get("/agent/stream").status_code == 401
    assert client.get("/agent/stream", headers=AUTH).status_code == 501


def test_unread_results_do_not_pile_up(tmp_path):
    from app.hub import RESULT_LIMIT

    app, conn, client = _seeded(tmp_path)
    for n in range(100):
        assert client.post("/agent/result", json={"ok": True, "n": n},
                           headers=AUTH).status_code == 200
    kept = [app.state.hub.take_result("gw-1") for _ in range(100)]
    assert sum(1 for r in kept if r is not None) == RESULT_LIMIT
    # The oldest answers went first; the newest ones are still there.
    assert kept[0]["n"] == 100 - RESULT_LIMIT
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `python3 -m pytest tests/test_agent_api.py -v`
Expected: FAILED. Модуль уже существует, поэтому падения поведенческие, а не на
импорте: **7 failed, 7 passed**, и ни один тест не зависает — именно так
проверено на копии репозитория. Падают ровно новые тесты:

- `test_a_non_finite_poll_timeout_is_refused` — `nan`, `inf`, `-inf` отдают 200
  (команда уже ждала в очереди), а не 400;
- `test_a_negative_poll_timeout_is_refused` — `ValueError: 'timeout' must be a
  non-negative number` из `hub.take_command`, то есть 500, а не 400;
- `test_a_second_poll_for_one_device_does_not_wait` — `AttributeError: 'Hub'
  object has no attribute 'acquire_poll'`;
- `test_a_live_code_and_a_dead_code_look_the_same` — мёртвый код отвечает
  `bad or expired code`, живой с коротким секретом — `bad secret`;
- `test_a_body_that_is_not_an_object_is_refused` — 500 на не-JSON, пустом теле,
  строке и массиве;
- `test_the_stream_needs_the_secret` — `501 == 401`, то есть поток отвечает
  без секрета;
- `test_unread_results_do_not_pile_up` — `ImportError: cannot import name
  'RESULT_LIMIT' from 'app.hub'`.

(Если запустить этот файл на базе до Task 12, падают все 14: маршрутов
`/agent/*` ещё нет, и каждый запрос отвечает 404.)

- [ ] **Step 3: Реализовать шину и эндпойнты**

Шина `Hub` создана в Task 9; здесь она получает два свойства, которых у неё не
было: один long-poll на устройство и предел очереди результатов. Оба — в
`app/hub.py`, оба проверяются тестами этой задачи.

`app/agent_api.py`:

```python
import asyncio
import hashlib
import json
import math
import time

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import Response

router = APIRouter()

# What the phone reports about itself, and the column each answer lands in.
_REPORTED = (("model", "model"), ("os_version", "os"), ("app_version", "app_version"))


def _device_by_secret(request: Request) -> str:
    """The device that sent this request, found by its secret."""
    conn = request.app.state.db
    header = request.headers.get("Authorization", "")
    scheme, _, secret = header.partition(" ")
    if scheme.lower() != "bearer" or not secret:
        raise HTTPException(status_code=401, detail="no secret")
    digest = hashlib.sha256(secret.encode()).hexdigest()
    row = conn.execute("SELECT id FROM devices WHERE secret_hash = ?",
                       (digest,)).fetchone()
    if row is None:
        raise HTTPException(status_code=401, detail="unknown device")
    return row["id"]


async def _body(request: Request) -> dict:
    """The request body as an object; anything else is the caller's mistake."""
    try:
        body = await request.json()
    except ValueError:
        raise HTTPException(status_code=400, detail="bad body")
    if not isinstance(body, dict):
        raise HTTPException(status_code=400, detail="bad body")
    return body


def _poll_timeout(raw: str) -> float:
    """Seconds to wait: finite, never negative, never more than a minute.

    `queue.get(timeout=nan)` never returns, so an unbounded wait would hold a
    worker thread forever and forty of them would leave the panel unable to
    answer or even to shut down; a negative one raises instead of answering.
    """
    try:
        value = float(raw)
    except ValueError:
        raise HTTPException(status_code=400, detail="bad timeout")
    if not math.isfinite(value) or value < 0:
        raise HTTPException(status_code=400, detail="bad timeout")
    return min(value, 60)


def _store_reported(conn, device_id: str, body: dict, extra: dict) -> None:
    """Write what the phone reported about itself.

    A key the phone did not send leaves its column alone — an absent key must
    not blank what the administrator sees.  The line's name is never taken
    from the body: the administrator named it.  The column names come from
    `extra` and `_REPORTED`, never from the request.
    """
    fields = dict(extra)
    for column, key in _REPORTED:
        if key in body:
            fields[column] = str(body[key])
    assignments = ", ".join(f"{column} = ?" for column in fields)
    conn.execute(f"UPDATE devices SET {assignments} WHERE id = ?",
                 (*fields.values(), device_id))
    conn.commit()


def _pair(conn, body: dict) -> dict:
    """The pairing itself; runs on a worker thread, not on the event loop."""
    code = str(body.get("code", ""))
    secret = str(body.get("device_secret", ""))
    row = conn.execute(
        "SELECT device_id, expires_at, used_at FROM pairing_codes WHERE code = ?",
        (code,)).fetchone()
    now = int(time.time() * 1000)
    live = row is not None and not row["used_at"] and row["expires_at"] >= now
    if not live or len(secret) < 16:
        # One answer for every failure, and the code stays unused: a caller
        # who can tell a dead code from a live one could sweep the six-digit
        # space without burning it, and a refused probe must not cost the real
        # phone its code.
        raise HTTPException(status_code=400, detail="pairing refused")
    digest = hashlib.sha256(secret.encode()).hexdigest()
    _store_reported(conn, row["device_id"], body,
                    {"secret_hash": digest, "paired_at": now})
    conn.execute("UPDATE pairing_codes SET used_at = ? WHERE code = ?", (now, code))
    conn.commit()
    return {"device_id": row["device_id"]}


def _store_status(conn, device_id: str, body: dict) -> None:
    now = int(time.time() * 1000)
    conn.execute(
        "INSERT INTO device_status(device_id, payload, collected_at) VALUES(?,?,?)"
        " ON CONFLICT(device_id) DO UPDATE SET payload = excluded.payload,"
        " collected_at = excluded.collected_at",
        (device_id, json.dumps(body), now))
    conn.execute("UPDATE devices SET last_seen_ms = ? WHERE id = ?", (now, device_id))
    conn.commit()


@router.post("/agent/pair")
async def pair(request: Request):
    """Exchange a one-time code for the device secret."""
    body = await _body(request)
    return await asyncio.to_thread(_pair, request.app.state.db, body)


@router.post("/agent/hello")
async def hello(request: Request):
    device_id = await asyncio.to_thread(_device_by_secret, request)
    body = await _body(request)
    await asyncio.to_thread(_store_reported, request.app.state.db, device_id, body,
                            {"last_seen_ms": int(time.time() * 1000)})
    return {"ok": True}


@router.post("/agent/status")
async def status(request: Request):
    device_id = await asyncio.to_thread(_device_by_secret, request)
    body = await _body(request)
    await asyncio.to_thread(_store_status, request.app.state.db, device_id, body)
    return {"ok": True}


@router.get("/agent/poll")
def poll(request: Request):
    """Wait for a command.  Empty answer means: nothing to do."""
    device_id = _device_by_secret(request)
    timeout = _poll_timeout(request.query_params.get("timeout", "25"))
    hub = request.app.state.hub
    if not hub.acquire_poll(device_id):
        # One long-poll per device: a second waiter would split the command
        # stream and hold a worker thread for nothing.
        return Response(status_code=204)
    try:
        command = hub.take_command(device_id, timeout)
    finally:
        hub.release_poll(device_id)
    if command is None:
        return Response(status_code=204)
    return command


@router.post("/agent/result")
async def result(request: Request):
    device_id = await asyncio.to_thread(_device_by_secret, request)
    body = await _body(request)
    request.app.state.hub.put_result(device_id, body)
    return {"ok": True}


@router.get("/agent/stream")
async def stream(request: Request):
    await asyncio.to_thread(_device_by_secret, request)
    # Stage 1: the channel exists, the bytes arrive in stages 2 and 3.
    return Response(status_code=501)
```

`app/hub.py` — файл заменяется целиком:

```python
import queue
import threading

# A line whose answers nobody reads must not fill the panel's memory: once a
# device passes this many unread results, the oldest ones are dropped.
RESULT_LIMIT = 64


class Hub:
    """The live link between the panel and the devices."""

    def __init__(self):
        self._lock = threading.Lock()
        self._commands: dict[str, queue.Queue] = {}
        self._results: dict[str, queue.Queue] = {}
        self._streams: set[tuple[str, str]] = set()
        self._polling: set[str] = set()

    def _q(self, store: dict, device_id: str) -> queue.Queue:
        with self._lock:
            if device_id not in store:
                store[device_id] = queue.Queue()
            return store[device_id]

    def queue_command(self, device_id: str, command: str, args: dict) -> None:
        self._q(self._commands, device_id).put({"command": command, "args": args})

    def take_command(self, device_id: str, timeout: float):
        try:
            return self._q(self._commands, device_id).get(timeout=timeout)
        except queue.Empty:
            return None

    def put_result(self, device_id: str, result: dict) -> None:
        results = self._q(self._results, device_id)
        while results.qsize() >= RESULT_LIMIT:
            try:
                results.get_nowait()
            except queue.Empty:
                break
        results.put(result)

    def take_result(self, device_id: str):
        try:
            return self._q(self._results, device_id).get_nowait()
        except queue.Empty:
            return None

    def acquire_poll(self, device_id: str) -> bool:
        """Take the one long-poll slot of a device; False when it is taken."""
        with self._lock:
            if device_id in self._polling:
                return False
            self._polling.add(device_id)
            return True

    def release_poll(self, device_id: str) -> None:
        with self._lock:
            self._polling.discard(device_id)

    def register_stream(self, device_id: str, channel: str) -> None:
        with self._lock:
            self._streams.add((device_id, channel))

    def unregister_stream(self, device_id: str, channel: str) -> None:
        with self._lock:
            self._streams.discard((device_id, channel))

    def has_stream(self, device_id: str, channel: str) -> bool:
        with self._lock:
            return (device_id, channel) in self._streams
```

В `app/main.py`, в `create_app`:

```python
    from . import agent_api
    app.include_router(agent_api.router)
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `python3 -m pytest tests/test_agent_api.py -v`
Expected: 14 passed. Полный набор (`python3 -m pytest tests -v`) — 38 passed.

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/agent_api.py app/hub.py app/main.py tests/test_agent_api.py
git commit -m "fix: границы long-poll, единый отказ привязки, работа с БД вне цикла событий"
```

---

### Task 13: API панели

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/app/panel_api.py`
- Modify: `~/Desktop/Minimax/fleet-console/app/main.py` (подключить `panel_api.router`)
- Test: `~/Desktop/Minimax/fleet-console/tests/test_panel_api.py`

**Interfaces:**
- Consumes: `app.permissions`, `app.hub.Hub`, `app.auth.current_user`.
- Produces (префикс `/api`):
  - `GET /api/devices` — карточки доступных линий (JSON).
  - `GET /api/devices/{id}` — одна линия.
  - `GET /api/devices/{id}/journal?limit=100` — журнал (команда `journal` + результат).
  - `POST /api/devices/{id}/sms` `{to, text}` — требует `sms_send`.
  - `POST /api/devices/{id}/ussd` `{code}` — требует `ussd`.
  - `POST /api/devices/{id}/listen` / `DELETE /api/devices/{id}/listen` — требует `listen`.
  - `GET /events` — SSE: обновления карточек и результаты команд.

  Порядок проверки в каждом эндпойнте: **сначала сессия** (иначе 401), потом
  право на конкретную линию и функцию (иначе 403), и только затем существование
  линии (иначе 404). Права проверяются на сервере перед каждой командой —
  телефон новых прав не получает. Порядок «право раньше существования» не
  случаен: агент без доступа получает 403 и не может перебором выяснить, какие
  линии существуют, а админ на несуществующей линии получает 404, а не команду
  в очередь несуществующему устройству.

  Ответ телефона не несёт идентификатора команды, поэтому `_run_command`
  сначала вычищает очередь результатов линии: всё, что там лежит, — ответы на
  команды, от которых панель уже отказалась (`pending: true`). Остаточное
  ограничение — ответ, пришедший с опозданием прямо во время ожидания
  следующей команды, будет приписан ей; в этапе 1 оно записывается в журнал
  как известное, а не чинится: идентификатор потребовал бы правки приложения.

  Два правила, общие для всех эндпойнтов этой задачи:

  1. **Ни одного обращения к SQLite на цикле событий.** `send_sms`, `ussd` и
     `events` — `async def` (тело и поток), поэтому проверки сессии, права и
     существования линии уходят в поток одним вызовом `_prepare_async`, а
     чтение статусов в SSE — через `asyncio.to_thread(_status_rows, …)`.
     Синхронные эндпойнты выполняются в пуле потоков и зовут `_prepare`
     напрямую. Ровно тот же дефект в Task 12 стоил панели 5,54 с простоя и
     500-го ответа при удержанной пишущей блокировке.
  2. **Тело принимается и как JSON, и как HTML-форма.** Страница линии (Task
     15) отправляет обычную HTMX-форму, то есть `application/x-www-form-urlencoded`,
     а API отвечает тем, кто говорит на JSON. `_payload()` разбирает оба вида;
     не-JSON и не-объект дают 400, а не 500. `limit` у журнала разбирается с
     перехватом `ValueError` (400) и зажимается в `[1, 500]`: телефон на
     отрицательном лимите падает без ответа.

  Ещё четыре правила, добавленные по итогам ревью этой задачи:

  3. **Отобранный `view` действительно отбирает.** `visible_devices` знает
     только о выданных линиях, поэтому список карточек и поток SSE
     продолжали бы отдавать телеметрию после снятой галочки. `_visible()`
     требует для каждой линии ещё и `permissions.may(…, "view")`.
  4. **Поток SSE перепроверяет права на каждом тике.** `allowed` считается
     заново внутри цикла, а не один раз при подключении: отозванная линия,
     снятый `view` или истёкшая сессия обязаны остановить поток сразу, не
     дожидаясь переподключения браузера. До открытия потока проверка выполняется
     один раз — анонимный получает 401, а не пустой поток.
  5. **Ожидание ответа телефона не держит поток из пула.** `take_result` не
     блокирует, поэтому `_run_command` ждёт на цикле событий. Прежний вариант
     занимал поток исполнителя на все десять секунд, а на VPS с двумя ядрами
     таких потоков шесть — шесть команд без ответа заставляли голодать поток
     SSE, то есть именно то, чего эта обёртка должна была избегать.
  6. **Действия пишутся в `audit_log`.** Спецификация §8.3 требует журнал
     действий с отдельной пометкой прослушки, USSD и отправки SMS; до сих пор
     у таблицы не было ни одного писателя. `_audit()` пишет строку для
     `listen_start`, `listen_stop`, `ussd` и `send_sms`: кто, какую линию, что
     сделал. `telegram_id` берётся из `telegram_identities`, потому что
     `current_user` его не возвращает.

- [ ] **Step 1: Написать падающий тест**

```python
from fastapi.testclient import TestClient

from app.db import connect, migrate
from app.hub import Hub
from app.main import create_app
from app import permissions
from conftest import _session_for, _settings


def _panel_client(tmp_path, user_id):
    """A client signed in as the given user."""
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, user_id))
    return app, conn, client


def _world(conn):
    """Two lines, an admin, an agent with a grant to the first line."""
    conn.execute("INSERT INTO users(id, display_name, role, created_at)"
                 " VALUES(1, 'Boss', 'admin', 0)")
    conn.execute("INSERT INTO users(id, display_name, role, created_at)"
                 " VALUES(2, 'Agent', 'agent', 0)")
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-1','One','x')")
    conn.execute("INSERT INTO devices(id, name, secret_hash) VALUES('gw-2','Two','y')")
    conn.execute("INSERT INTO device_grants(user_id, device_id, granted_at)"
                 " VALUES(2, 'gw-1', 0)")
    conn.commit()


def test_an_agent_only_sees_the_lines_granted_to_them(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    response = client.get("/api/devices")
    assert response.status_code == 200
    assert [d["id"] for d in response.json()] == ["gw-1"]


def test_anonymous_has_no_access(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    response = TestClient(app).get("/api/devices")
    assert response.status_code == 401


def test_ussd_is_refused_for_an_agent(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    response = client.post("/api/devices/gw-1/ussd", json={"code": "*100#"})
    assert response.status_code == 403


def test_an_agent_cannot_touch_a_line_without_a_grant(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    response = client.post("/api/devices/gw-2/ussd", json={"code": "*100#"})
    assert response.status_code == 403


def test_ussd_is_allowed_for_an_admin(tmp_path, monkeypatch):
    import app.panel_api
    # No phone is answering here, so the wait must be short.
    monkeypatch.setattr(app.panel_api, "RESULT_WAIT_SEC", 0.2)
    app, conn, client = _panel_client(tmp_path, 1)
    _world(conn)
    response = client.post("/api/devices/gw-1/ussd", json={"code": "*100#"})
    assert response.status_code == 200
    assert response.json()["pending"] is True


def test_a_form_post_is_accepted_as_well_as_json(tmp_path, monkeypatch):
    import app.panel_api
    monkeypatch.setattr(app.panel_api, "RESULT_WAIT_SEC", 0.2)
    app, conn, client = _panel_client(tmp_path, 1)
    _world(conn)
    # The line page posts an ordinary HTMX form, which is form-encoded.
    response = client.post("/api/devices/gw-1/ussd", data={"code": "*100#"})
    assert response.status_code == 200
    assert response.json()["pending"] is True


def test_a_malformed_journal_limit_is_refused(tmp_path):
    app, conn, client = _panel_client(tmp_path, 1)
    _world(conn)
    assert client.get("/api/devices/gw-1/journal?limit=abc").status_code == 400


def test_one_line_answers_with_its_card(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    conn.execute("INSERT INTO device_status(device_id, payload, collected_at)"
                 " VALUES('gw-1','{\"battery\":63}',1)")
    conn.commit()
    response = client.get("/api/devices/gw-1")
    assert response.status_code == 200
    card = response.json()
    assert card["id"] == "gw-1"
    assert card["name"] == "One"
    assert card["status"]["battery"] == 63


def test_a_revoked_view_stops_the_cards_and_the_stream(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    conn.execute("INSERT INTO device_status(device_id, payload, collected_at)"
                 " VALUES('gw-1','{\"battery\":63}',1)")
    permissions.set_capability(conn, 2, "view", False)
    conn.commit()
    assert client.get("/api/devices").json() == []
    with client.stream("GET", "/events") as stream:
        assert stream.status_code == 200
        assert next(stream.iter_lines()) == "data: []"


def test_the_stream_needs_a_session(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    # The answer must come before the stream opens, not inside it.
    assert TestClient(app).get("/events").status_code == 401


def test_a_command_is_written_to_the_action_journal(tmp_path, monkeypatch):
    import app.panel_api
    monkeypatch.setattr(app.panel_api, "RESULT_WAIT_SEC", 0.2)
    app, conn, client = _panel_client(tmp_path, 1)
    _world(conn)
    assert client.post("/api/devices/gw-1/ussd",
                       json={"code": "*100#"}).status_code == 200
    row = conn.execute("SELECT user_id, action, device_id, detail FROM audit_log"
                       ).fetchone()
    assert row["user_id"] == 1
    assert row["action"] == "ussd"
    assert row["device_id"] == "gw-1"
    assert "*100#" in row["detail"]


def test_the_command_carries_what_was_sent(tmp_path, monkeypatch):
    import app.panel_api
    monkeypatch.setattr(app.panel_api, "RESULT_WAIT_SEC", 0.2)
    app, conn, client = _panel_client(tmp_path, 1)
    _world(conn)
    assert client.post("/api/devices/gw-1/sms", json={
        "to": "+79990001122", "text": "hi"}).status_code == 200
    command = app.state.hub.take_command("gw-1", 1)
    assert command["command"] == "send_sms"
    assert command["args"] == {"to": "+79990001122", "text": "hi"}


def test_a_non_string_recipient_is_refused(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    response = client.post("/api/devices/gw-1/sms", json={
        "to": {"nope": 1}, "text": "hi"})
    assert response.status_code == 400


def test_an_agent_without_a_grant_cannot_probe_for_lines(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    # gw-9 does not exist, and the agent must not learn that from the answer.
    assert client.get("/api/devices/gw-9").status_code == 403
    assert client.get("/api/devices/gw-9/journal").status_code == 403
    admin = TestClient(app)
    admin.cookies.set("fleet-session", _session_for(app, 1))
    assert admin.get("/api/devices/gw-9").status_code == 404


def test_a_grant_revoked_mid_stream_stops_the_feed(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    conn.execute("INSERT INTO device_status(device_id, payload, collected_at)"
                 " VALUES('gw-1','{\"battery\":63}',1)")
    conn.commit()
    with client.stream("GET", "/events") as stream:
        # One iterator for the whole response: httpx refuses a second one.
        lines = stream.iter_lines()

        def next_data():
            """The next real SSE line; the protocol also emits blank ones."""
            for line in lines:
                if line:
                    return line
            raise AssertionError("the stream ended")

        assert "gw-1" in next_data()
        # The tab stays open; only the grant goes away.  The next tick must
        # notice without waiting for the browser to reconnect.
        permissions.revoke_grant(conn, 2, "gw-1")
        conn.commit()
        assert next_data() == "data: []"


def test_a_blank_sms_text_is_refused(tmp_path):
    app, conn, client = _panel_client(tmp_path, 2)
    _world(conn)
    # Whitespace is not a message: it would be queued and sent as nothing.
    assert client.post("/api/devices/gw-1/sms", json={
        "to": "+79990001122", "text": "   "}).status_code == 400


def test_the_command_wait_does_not_hold_a_pool_thread():
    import inspect

    import app.panel_api
    # A blocking wait wrapped in asyncio.to_thread would park a pool thread
    # for RESULT_WAIT_SEC and starve every open stream on a two-core box.
    assert inspect.iscoroutinefunction(app.panel_api._run_command)
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `python3 -m pytest tests/test_panel_api.py -v`
Expected: FAILED — 17 failed. Маршрутов `/api/*` ещё нет, поэтому каждый запрос отвечает 404 вместо ожидаемых 200/400/401/403.

- [ ] **Step 3: Реализовать**

`app/panel_api.py`:

```python
"""The panel's own API: what the browser talks to."""

import asyncio
import json
import time

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import StreamingResponse

from . import permissions
from .auth import current_user

router = APIRouter()

# How long an endpoint waits for the phone to answer a command.
RESULT_WAIT_SEC = 10.0

# The actions the design spec's journal singles out: прослушка, USSD, отправка SMS.
AUDITED = ("listen_start", "listen_stop", "ussd", "send_sms")


def _user_or_401(request: Request):
    user = current_user(request)
    if user is None:
        raise HTTPException(status_code=401, detail="not signed in")
    return user


def _may_or_403(request: Request, device_id: str, capability: str):
    """The signed-in user, if they may do this on this line."""
    user = _user_or_401(request)
    if not permissions.may(request.app.state.db, user["id"], device_id, capability):
        raise HTTPException(status_code=403, detail="not allowed")
    return user


def _device_or_404(conn, device_id: str):
    row = conn.execute("SELECT id, name FROM devices WHERE id = ?",
                       (device_id,)).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="no such line")
    return row


def _card(conn, device_id: str) -> dict:
    """One line as the dashboard shows it — the shape `GET /api/devices` lists.

    `GET /api/devices/{id}` answers the same object, not a bare id: the brief
    describes it as «одна линия», and a caller that has to fetch the list to
    learn anything about the line it just asked for has no use for it.
    """
    device = _device_or_404(conn, device_id)
    status = conn.execute(
        "SELECT payload, collected_at FROM device_status WHERE device_id = ?",
        (device_id,)).fetchone()
    return {
        "id": device["id"],
        "name": device["name"],
        "status": json.loads(status["payload"]) if status else None,
        "collected_at": status["collected_at"] if status else 0,
    }


def _visible(conn, user_id: int) -> list[str]:
    """Lines this user may see: granted **and** allowed to view.

    `permissions.visible_devices` knows only about grants, so a revoked `view`
    would leave the cards and the live stream flowing: the administrator
    unchecks the box and nothing changes.
    """
    return [device_id for device_id in permissions.visible_devices(conn, user_id)
            if permissions.may(conn, user_id, device_id, "view")]


def _cards(conn, user_id: int) -> list[dict]:
    return [_card(conn, device_id) for device_id in _visible(conn, user_id)]


async def _payload(request: Request) -> dict:
    """The request body as an object: JSON, or an ordinary HTML form.

    The line page posts a plain HTMX form, which is form-encoded, while the
    API answers callers that speak JSON.  Anything else is the caller's
    mistake.
    """
    try:
        body = await request.json()
    except ValueError:
        form = await request.form()
        return {key: str(value) for key, value in form.items()}
    if not isinstance(body, dict):
        raise HTTPException(status_code=400, detail="bad body")
    return body


def _text(body: dict, key: str) -> str:
    """A string field, or 400: a dict or a list would reach the phone as text."""
    value = body.get(key, "")
    if not isinstance(value, str):
        raise HTTPException(status_code=400, detail=f"bad {key}")
    return value


def _prepare(request: Request, device_id: str, capability: str):
    """Session, then permission, then the line's existence — in that order."""
    user = _may_or_403(request, device_id, capability)
    _device_or_404(request.app.state.db, device_id)
    return user


async def _prepare_async(request: Request, device_id: str, capability: str):
    """The same three checks, off the event loop.

    Every endpoint here is `async def` because it reads a body or a query, so
    every SQLite call has to go through a thread: a held write lock on the
    loop stalls the whole panel, measured in Task 12 at 5.54 s with a 500 for
    the unlucky request.
    """
    return await asyncio.to_thread(_prepare, request, device_id, capability)


def _allowed_devices(request: Request) -> set:
    user = _user_or_401(request)
    return set(_visible(request.app.state.db, user["id"]))


def _status_rows(conn):
    return conn.execute(
        "SELECT device_id, payload, collected_at FROM device_status").fetchall()


def _audit(conn, user, device_id: str, command: str, args: dict) -> None:
    """Who did what to which line — the design spec's action journal.

    `current_user` returns no Telegram id, so it comes from the identity table;
    a user without a linked account leaves the column empty.
    """
    row = conn.execute(
        "SELECT telegram_id FROM telegram_identities WHERE user_id = ?"
        " ORDER BY linked_at LIMIT 1", (user["id"],)).fetchone()
    conn.execute(
        "INSERT INTO audit_log(at_ms, user_id, telegram_id, action, device_id,"
        " detail) VALUES(?,?,?,?,?,?)",
        (int(time.time() * 1000), user["id"],
         row["telegram_id"] if row else "", command, device_id,
         json.dumps(args, ensure_ascii=False)))
    conn.commit()


async def _run_command(request: Request, device_id: str, command: str,
                       args: dict, user):
    """Send a command to the phone and wait a little for the answer.

    The wait lives on the event loop: `take_result` does not block, so no pool
    thread is held for ten seconds.  Holding one starved every other user of
    the same executor — the SSE stream among them — on a small VPS, where the
    default executor has only a handful of threads.
    """
    hub = request.app.state.hub
    if command in AUDITED:
        await asyncio.to_thread(_audit, request.app.state.db, user,
                                device_id, command, args)
    # The phone's answer carries no command id (spec §5 does not require one),
    # so anything left in the queue belongs to a command the panel already gave
    # up on.  Drop it first, or this command would read a stale answer as its
    # own.  What remains is a late answer arriving during this wait; that is
    # recorded as a known limitation, not fixed here.
    while hub.take_result(device_id) is not None:
        pass
    hub.queue_command(device_id, command, args)
    deadline = time.monotonic() + RESULT_WAIT_SEC
    while time.monotonic() < deadline:
        result = hub.take_result(device_id)
        if result is not None:
            return result
        await asyncio.sleep(0.05)
    # The phone is slow or offline: the command is already queued.
    return {"ok": False, "pending": True}


@router.get("/api/devices")
async def devices(request: Request):
    user = await asyncio.to_thread(_user_or_401, request)
    return await asyncio.to_thread(_cards, request.app.state.db, user["id"])


@router.get("/api/devices/{device_id}")
async def device(request: Request, device_id: str):
    await _prepare_async(request, device_id, "view")
    return await asyncio.to_thread(_card, request.app.state.db, device_id)


@router.get("/api/devices/{device_id}/journal")
async def journal(request: Request, device_id: str):
    user = await _prepare_async(request, device_id, "call_log")
    try:
        limit = int(request.query_params.get("limit", 100))
    except ValueError:
        raise HTTPException(status_code=400, detail="bad limit")
    # The phone's own take() refuses a negative limit, so clamp here.
    return await _run_command(request, device_id, "journal",
                              {"limit": min(max(limit, 1), 500)}, user)


@router.post("/api/devices/{device_id}/sms")
async def send_sms(request: Request, device_id: str):
    user = await _prepare_async(request, device_id, "sms_send")
    body = await _payload(request)
    to = _text(body, "to").strip()
    text = _text(body, "text")
    if not to:
        raise HTTPException(status_code=400, detail="no recipient")
    # Blank after stripping is refused; the text itself is sent as typed.
    if not text.strip():
        raise HTTPException(status_code=400, detail="no text")
    return await _run_command(request, device_id, "send_sms",
                              {"to": to, "text": text}, user)


@router.post("/api/devices/{device_id}/ussd")
async def ussd(request: Request, device_id: str):
    user = await _prepare_async(request, device_id, "ussd")
    body = await _payload(request)
    code = _text(body, "code").strip()
    if not code:
        raise HTTPException(status_code=400, detail="no code")
    return await _run_command(request, device_id, "ussd", {"code": code}, user)


@router.post("/api/devices/{device_id}/listen")
async def listen_start(request: Request, device_id: str):
    user = await _prepare_async(request, device_id, "listen")
    return await _run_command(request, device_id, "listen_start", {}, user)


@router.delete("/api/devices/{device_id}/listen")
async def listen_stop(request: Request, device_id: str):
    user = await _prepare_async(request, device_id, "listen")
    return await _run_command(request, device_id, "listen_stop", {}, user)


@router.get("/events")
async def events(request: Request):
    """Live updates for the dashboard."""
    # 401 before the stream opens, not after it has started.
    await asyncio.to_thread(_allowed_devices, request)

    async def stream():
        last = ""
        while True:
            if await request.is_disconnected():
                break
            try:
                # Re-checked every tick: a revoked grant, a revoked `view` or an
                # expired session must stop the stream at once, without waiting
                # for the browser to reconnect.
                allowed = await asyncio.to_thread(_allowed_devices, request)
            except HTTPException:
                break
            rows = await asyncio.to_thread(_status_rows, request.app.state.db)
            chunk = json.dumps([
                {"device_id": r["device_id"],
                 "payload": json.loads(r["payload"]),
                 "collected_at": r["collected_at"]}
                for r in rows if r["device_id"] in allowed])
            if chunk != last:
                last = chunk
                yield f"data: {chunk}\n\n"
            await asyncio.sleep(2)

    return StreamingResponse(stream(), media_type="text/event-stream")
```

В `app/main.py`, в `create_app`:

```python
    from . import panel_api
    app.include_router(panel_api.router)
```

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `python3 -m pytest tests/test_panel_api.py -v`
Expected: 17 passed. Полный набор (`python3 -m pytest tests -v`) — 55 passed.

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/panel_api.py app/main.py tests/test_panel_api.py
git commit -m "feat: API панели — карточки, журнал, SMS, USSD, прослушка"
```

---

### Task 14: Карточки линий

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/app/templates/index.html`
- Create: `~/Desktop/Minimax/fleet-console/app/templates/base.html`
- Create: `~/Desktop/Minimax/fleet-console/app/static/app.css`
- Create: `~/Desktop/Minimax/fleet-console/app/static/app.js`
- Create: `~/Desktop/Minimax/fleet-console/app/static/htmx.min.js` (локальная копия HTMX, в репозиторий — на CDN в рантайме панель не ходит)
- Modify: `~/Desktop/Minimax/fleet-console/app/panel_api.py` (добавить `GET /`)
- Test: `~/Desktop/Minimax/fleet-console/tests/test_pages.py`

**Interfaces:**
- Produces: `GET /` — дашборд (HTML).  Эндпойнт `GET /events` (SSE) реализован
  в Task 13 — здесь только клиентская подписка на него.

- [ ] **Step 1: Написать падающий тест**

```python
from fastapi.testclient import TestClient

from app.db import connect, migrate
from app.hub import Hub
from app.main import create_app
from app import permissions
from conftest import _agent, _device, _session_for, _settings


def test_the_dashboard_shows_a_card_per_line(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    _agent(conn, 2)
    _device(conn, "gw-1", "Bandit-1001")
    # granted_by is None: the agent is the only user in this database, and
    # device_grants.granted_by is a foreign key onto users(id).
    permissions.set_grant(conn, 2, "gw-1", None)
    conn.execute("INSERT INTO device_status(device_id, payload, collected_at)"
                 " VALUES('gw-1','{\"battery\":63,"
                 "\"sims\":[{\"carrier\":\"Beeline\","
                 "\"network_type\":\"LTE\"}]}',1)")
    conn.commit()
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, 2))
    response = client.get("/")
    assert response.status_code == 200
    body = response.text
    assert "Bandit-1001" in body
    assert "Beeline" in body
    # Spec §5: operator, number, network type and signal, per SIM.
    assert "LTE" in body


def test_an_anonymous_visitor_is_sent_to_the_login_page(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    client = TestClient(app)
    response = client.get("/", follow_redirects=False)
    assert response.status_code == 303
    assert response.headers["location"] == "/login"


def test_an_agent_who_may_only_look_gets_no_menu(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    _agent(conn, 2)
    _device(conn, "gw-1", "Bandit-1001")
    permissions.set_grant(conn, 2, "gw-1", None)
    # Everything but `view` is taken away; USSD and the remote screen were
    # never the agent's to have.
    for capability in ("call_log", "sms_read", "sms_send", "listen"):
        permissions.set_capability(conn, 2, capability, False)
    conn.commit()
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, 2))
    body = client.get("/").text
    assert "Bandit-1001" in body
    # Spec §5: an item the user may not use is not shown at all, and a menu
    # with nothing in it would look like a broken button.
    assert "⋯" not in body


def test_a_malformed_sims_value_does_not_break_the_page(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    _agent(conn, 2)
    _device(conn, "gw-1", "Bandit-1001")
    permissions.set_grant(conn, 2, "gw-1", None)
    # `/agent/status` stores the phone's body as it arrives and checks nothing
    # about its shape, so one bad device must not take the dashboard down for
    # everyone else.
    conn.execute("INSERT INTO device_status(device_id, payload, collected_at)"
                 " VALUES('gw-1','{\"battery\":63,\"sims\":5}',1)")
    conn.commit()
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, 2))
    response = client.get("/")
    assert response.status_code == 200
    assert "Bandit-1001" in response.text
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `python3 -m pytest tests/test_pages.py -v`
Expected: FAILED — 4 failed: маршрута `GET /` ещё нет, поэтому каждый запрос отвечает 404 вместо 200/303.

- [ ] **Step 3: Реализовать**

`base.html` — общая рамка, тёмная тема, подключение HTMX с локальной копии
(`app/static/htmx.min.js`, положенная в репозиторий), `app.css` — сетка
карточек, зелёная/серая точка SIP, «нет активной SIM» красной рамкой.

`index.html` — сетка карточек; каждая карточка показывает: имя, модель, ОС,
версию приложения, заряд, чипы SIM (оператор, номер, **тип сети**, уровень),
точку SIP, «N с назад», меню `⋯` с пунктами, разрешёнными текущему пользователю.
Тип сети — `network_type` из телеметрии: спецификация §5 требует по каждой SIM
оператора, номер, тип сети и уровень, и карточка без типа сети расходится с ней.

Меню `⋯` показывает только пункты, на которые `permissions.may` даёт право; если
у пользователя нет ни одного такого пункта, меню не рендерится вовсе — пустое
меню выглядит как сломанная кнопка.

Тело телеметрии приходит от телефона и хранится как есть: `/agent/status` не
проверяет его форму, поэтому страница терпит любую. `sims` может отсутствовать,
быть не списком (`"sims": 5`) или содержать не-объекты — карточка показывает то,
что есть, и отвечает 200. Одна сломанная линия не должна уводить дашборд у всех
остальных: `TypeError` на неитерируемом `sims` — это 500 на всю страницу.

«N с назад» считается по `device_status.collected_at`, а если телеметрии ещё
нет — по `devices.paired_at`: `last_seen_ms` остаётся 0 до первого `status`
(привязка пишет `paired_at`, но не `last_seen_ms`), и карточка иначе показала
бы «никогда» для только что привязанной линии.

`GET /` — синхронный `def`: он только читает БД и рендерит шаблон, а
синхронные эндпойнты FastAPI выполняет в пуле потоков, поэтому цикл событий
не блокируется.

`app/static/app.js` — подписка на `/events` через `EventSource`, обновление
карточек по `device_id`, относительное время «N с назад» пересчитывается на
стороне браузера раз в 30 секунд.

Если `settings.bootstrap_telegram_id` пуст, `index.html` показывает сверху
предупреждение «`FLEET_BOOTSTRAP_TELEGRAM_ID` не задан — первый вошедший стал
администратором; задайте переменную в `.env` и перезапустите панель».
Спецификация 8.1 требует и лог, и предупреждение в панели: лог пишет
`app/auth.py`, баннер — эта страница.

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `python3 -m pytest tests/test_pages.py -v`
Expected: 4 passed. Полный набор (`python3 -m pytest tests -v`) — 59 passed.

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/templates/base.html app/templates/index.html app/static/app.css \
        app/static/app.js app/static/htmx.min.js app/panel_api.py tests/test_pages.py
git commit -m "feat: дашборд карточек линий"
```

---

### Task 15: Страница линии: журнал, SMS, USSD

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/app/templates/device.html`
- Create: `~/Desktop/Minimax/fleet-console/app/templates/journal.html`
- Modify: `~/Desktop/Minimax/fleet-console/app/panel_api.py`
- Test: `~/Desktop/Minimax/fleet-console/tests/test_device_page.py`

**Interfaces:**
- Produces: `GET /devices/{id}` — страница линии; `GET /devices/{id}/journal` —
  фрагмент таблицы журнала для HTMX.

- [ ] **Step 1: Написать падающий тест**

```python
from fastapi.testclient import TestClient

from app.db import connect, migrate
from app.hub import Hub
from app.main import create_app
from app import permissions
from conftest import _agent, _device, _session_for, _settings


def test_the_device_page_lists_the_journal(tmp_path):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    _agent(conn, 2)
    _device(conn, "gw-1", "Bandit-1001")
    # granted_by is None: the agent is the only user in this database, and
    # device_grants.granted_by is a foreign key onto users(id).
    permissions.set_grant(conn, 2, "gw-1", None)
    conn.commit()
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, 2))
    response = client.get("/devices/gw-1")
    assert response.status_code == 200
    assert "Журнал" in response.text


def test_the_journal_fragment_renders_what_the_phone_answered(tmp_path, monkeypatch):
    import app.panel_api
    # No phone is answering here, so the wait must be short.
    monkeypatch.setattr(app.panel_api, "RESULT_WAIT_SEC", 0.2)
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    _agent(conn, 2)
    _device(conn, "gw-1", "Bandit-1001")
    permissions.set_grant(conn, 2, "gw-1", None)
    conn.commit()
    answer = {"ok": True, "entries": [
        {"direction": "IN", "number": "+79990001122", "timestamp": 1700000000000,
         "duration": 42, "type": "CALL", "text": "", "status": "OK"}]}
    real_queue = app.state.hub.queue_command

    def queue_and_answer(device_id, command, args):
        real_queue(device_id, command, args)
        # The wait drops answers that were already waiting, so the phone's
        # answer has to arrive after the command is queued.
        app.state.hub.put_result(device_id, answer)

    monkeypatch.setattr(app.state.hub, "queue_command", queue_and_answer)
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, 2))
    response = client.get("/devices/gw-1/journal")
    assert response.status_code == 200
    body = response.text
    # An HTML table, not the API's JSON: HTMX swaps the body in as markup.
    assert "+79990001122" in body
    assert "42" in body


def test_the_journal_fragment_says_so_when_the_phone_does_not_answer(tmp_path,
                                                                    monkeypatch):
    import app.panel_api
    monkeypatch.setattr(app.panel_api, "RESULT_WAIT_SEC", 0.2)
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    _agent(conn, 2)
    _device(conn, "gw-1", "Bandit-1001")
    permissions.set_grant(conn, 2, "gw-1", None)
    conn.commit()
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, 2))
    response = client.get("/devices/gw-1/journal")
    assert response.status_code == 200
    # The command is queued and nothing came back: Russian text, not JSON.
    assert "не ответил" in response.text
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `python3 -m pytest tests/test_device_page.py -v`
Expected: FAILED — 3 failed. Маршрутов `GET /devices/{id}` и `GET /devices/{id}/journal` ещё нет, поэтому каждый запрос отвечает 404.

- [ ] **Step 3: Реализовать**

Страница: телеметрия сверху, форма отправки SMS (номер + текст), поле USSD
(только для админа — иначе не рендерится вовсе), таблица журнала (звонки и
SMS, направление, номер, длительность/текст, время).

`GET /devices/{id}` — синхронный `def`, который только читает БД и рендерит
шаблон. **Сама страница не ждёт телефон:** журнал приходит отдельным HTMX-запросом
уже после загрузки страницы. Иначе страница вставала бы на `RESULT_WAIT_SEC`
(10 с) при каждом открытии линии, у которой нет ответа, — и цикл событий при
этом не страдает только потому, что эндпойнт синхронный. Формы SMS и USSD
отправляются как обычные HTMX-формы: Task 13 принимает и JSON, и
`application/x-www-form-urlencoded`.

**Журнал подгружается не из API, а своим фрагментом** `GET /devices/{id}/journal`,
который рендерит `journal.html`. `/api/devices/{id}/journal` отдаёт JSON, а HTMX
вставляет тело ответа в страницу как разметку — по плану раньше на месте
таблицы оказывался сырой JSON. Фрагмент — `async def`: он ждёт телефон до
`RESULT_WAIT_SEC`, поэтому ждёт на цикле событий, а не в потоке пула; команду
ставит и ждёт тот же `_run_command`, а право проверяет
`_prepare_async(request, device_id, "call_log")`.

Что отвечает телефон на команду `journal` (приложение: `FleetAgent.journalResult`
и `GatewayService.journalJson`): `{"ok": true, "entries": [...]}`, где у каждой
записи `direction` — `"IN"` или `"OUT"`, `number`, `timestamp` в миллисекундах,
`duration` в секундах, `type` — `"CALL"` или `"SMS"`, `text` (у SMS) и `status`.
Если телефон не ответил за `RESULT_WAIT_SEC`, панель отдаёт
`{"ok": false, "pending": true}` — фрагмент пишет по-русски «Телефон не ответил.»
и таблицу не рисует. Пустой журнал (`entries: []`) — строка «Журнал пуст.»

Что страница вправе показать, решает `permissions.may(conn, user_id, device_id, …)`:
форма SMS — только при `sms_send`, поле USSD — только при `ussd` (право
администратора в любом случае, `ADMIN_ONLY`), фрагмент журнала — только при
`call_log`. Без сессии страница отвечает `RedirectResponse("/login", status_code=303)`,
как `GET /` из Task 14; 401 остаётся за API.

Ошибки показываются **по-русски**: `detail` в ответах API английский
(`"not allowed"`, `"no such line"`, `"no recipient"`), и страница не выводит
его дословно, а пишет свой текст по коду ответа: 403 — «Нет доступа к этой
линии», 404 — «Линия не найдена», 401 — перенаправление на `/login`.

**Формы отправляют команды и показывают ответ телефона.** `POST /api/devices/{id}/sms`
и `POST /api/devices/{id}/ussd` отвечают JSON, поэтому HTMX-форма идёт с
`hx-swap="none"`: иначе в страницу вставился бы сырой JSON. Итог пишет `app.js`
в блок результата под формой — иначе USSD был бы бесполезен: спецификация §8
говорит, что ответ оператора возвращается в панель.

- 200 и `{"ok": true, "response": "…"}` (USSD) — «Ответ оператора:» и сам ответ;
- 200 и `{"ok": true, "id": "…"}` (SMS) — «SMS отправлено.»;
- 200 и `{"ok": false, "pending": true}` — «Телефон не ответил. Команда поставлена
  в очередь.»;
- 200 и `{"ok": false, "error": …}` — «Телефон отказался выполнить команду.»
  (текст ошибки не показываем: он английский);
- 400 — «Проверьте номер и текст.» для SMS, «Проверьте код USSD.» для USSD;
- 403 и 404 — как выше.

Текст, который пришёл с телефона или от оператора (ответ USSD, `text`, `number`
и `status` в журнале), вставляется **только как текст**: в `app.js` через
`textContent`, в шаблонах Jinja2 — без `|safe`. Это данные извне, а панель
открыта по HTTPS.

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `python3 -m pytest tests/test_device_page.py -v`
Expected: 3 passed. Полный набор (`python3 -m pytest tests -v`) — 62 passed.

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/templates/device.html app/templates/journal.html app/panel_api.py \
        tests/test_device_page.py
git commit -m "feat: страница линии — журнал, SMS, USSD"
```

---

### Task 16: Админка — агенты, линии, функции, привязки

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/app/templates/admin.html`
- Create: `~/Desktop/Minimax/fleet-console/app/admin_api.py`
- Modify: `~/Desktop/Minimax/fleet-console/app/main.py` (подключить `admin_api.router`)
- Test: `~/Desktop/Minimax/fleet-console/tests/test_admin_api.py`

**Interfaces:**
- Produces (префикс `/admin`, только для админа):
  - `GET /admin` — страница.
  - `POST /admin/users` `{display_name}` — создать агента.
  - `POST /admin/users/{id}/grants` `{device_ids: [...]}` — выдать линии.
  - `POST /admin/users/{id}/capabilities` `{capability, allowed}` — забрать/дать функцию.
  - `POST /admin/telegram/link` `{telegram_id, user_id}` — привязать Telegram к агенту.
  - `GET /admin/pending` — ожидающие привязки.
  - `POST /admin/devices` `{name}` — создать линию и получить код привязки.
  - `GET /admin/audit` — журнал действий.

- [ ] **Step 1: Написать падающий тест**

```python
from fastapi.testclient import TestClient

from app.db import connect, migrate
from app.hub import Hub
from app.main import create_app
from app import permissions
from conftest import _agent, _device, _session_for, _settings


def _admin_client(tmp_path, user_id):
    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path), db=conn, hub=Hub())
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, user_id))
    return app, conn, client


def test_an_agent_cannot_reach_the_administration(tmp_path):
    app, conn, client = _admin_client(tmp_path, 2)
    _agent(conn, 2)
    conn.commit()
    assert client.get("/admin").status_code == 403


def test_the_administrator_can_take_a_function_back(tmp_path):
    app, conn, client = _admin_client(tmp_path, 1)
    _agent(conn, 1, role="admin")
    _agent(conn, 2)
    _device(conn, "gw-1")
    permissions.set_grant(conn, 2, "gw-1", 1)
    permissions.set_capability(conn, 2, "listen", True)
    conn.commit()
    assert permissions.may(conn, 2, "gw-1", "listen")
    response = client.post("/admin/users/2/capabilities",
                           json={"capability": "listen", "allowed": False})
    assert response.status_code == 200
    assert not permissions.may(conn, 2, "gw-1", "listen")


def test_a_pairing_code_is_issued_for_a_new_line(tmp_path):
    app, conn, client = _admin_client(tmp_path, 1)
    _agent(conn, 1, role="admin")
    conn.commit()
    response = client.post("/admin/devices", json={"name": "Bandit-1002"})
    assert response.status_code == 200
    assert len(response.json()["code"]) == 6
```

- [ ] **Step 2: Убедиться, что тест падает**

Run: `python3 -m pytest tests/test_admin_api.py -v`
Expected: FAILED — 3 failed. Маршрутов `/admin/*` ещё нет, поэтому `GET /admin` отвечает 404 вместо 403, а оба POST — 404 вместо 200.

- [ ] **Step 3: Реализовать**

Каждый эндпойнт сначала спрашивает сессию (`current_user`), потом проверяет
`permissions.is_admin(conn, user_id)` и отвечает 403 иначе.

`POST /admin/devices` заводит линию: **идентификатор назначает панель**
(`"gw-" + 6 случайных hex`), в `devices` появляется строка с пустым
`secret_hash`, и выдаётся код привязки — шесть цифр, `expires_at` = now + 10 минут,
одноразовый (в `pairing_codes`). Телефон по этому коду получает `device_id` линии
и свой секрет — см. Task 12.

Четыре требования, каждое из которых ловит ошибку, уже случившуюся в этом плане:

1. **Единицы времени — миллисекунды.** `pairing_codes.created_at` и
   `expires_at` пишутся как `int(time.time() * 1000)` и
   `now_ms + 600_000`: `/agent/pair` (Task 12) сравнивает `expires_at` именно с
   миллисекундами, и код в секундах будет просрочен в момент выдачи. `audit_log.at_ms`
   — тоже миллисекунды.
2. **Пустой `secret_hash` — это `''`, а не `NULL`:** колонка `NOT NULL`. Строка
   с `''` не совпадёт ни с одним `sha256`-дайджестом, поэтому непривязанная
   линия не может выдать себя за привязанную.
3. **Код привязки уникален.** `pairing_codes.code` — первичный ключ, поэтому
   при совпадении с уже выданным кодом `INSERT` даст `IntegrityError` и 500:
   сгенерируйте другой код и повторите вставку.
4. **Тело принимается и как JSON, и как HTML-форма.** Страница админки —
   HTMX, то есть `application/x-www-form-urlencoded`; `device_ids` форма
   присылает повторяющимися ключами, поэтому список читается через
   `form.getlist("device_ids")`, а из JSON — как `body["device_ids"]`. Тело
   не-JSON и не-объект даёт 400, а не 500.

Эндпойнты, которые читают тело, — `async def`, поэтому вся работа с SQLite у
них уходит в `asyncio.to_thread` (как `_prepare_async` в Task 13): админка —
место, где запись в БД идёт чаще всего, а удержанная блокировка на цикле
событий встаёт на всю панель.

Ошибки в `admin.html` показываются **по-русски**: `detail` в ответах API
английский, и страница не выводит его дословно, а пишет свой текст по коду
ответа.

Каждое изменение (выдача прав, привязка Telegram, создание линии) пишется
в `audit_log`: `at_ms`, `user_id`, `telegram_id`, `action`, `device_id`, `detail`.

`telegram_id` в `audit_log` — это Telegram-аккаунт администратора, выполнившего
действие. `current_user` возвращает только `id`, `display_name` и `role`, поэтому
`admin_api` берёт его из `telegram_identities`
(`SELECT telegram_id FROM telegram_identities WHERE user_id = ? ORDER BY linked_at LIMIT 1`),
а если строки нет — пишет пустую строку (колонка `NOT NULL DEFAULT ''`).

`POST /admin/users/{id}/grants` с `{device_ids: [...]}` **заменяет** набор линий
агента целиком: строки, которых нет в списке, отзываются через
`permissions.revoke_grant`. Форма в `admin.html` присылает полный выбор, а не
приращение.

**Каждый эндпойнт обязан делать `conn.commit()`** — закреплённый тест читает
результат через собственное соединение сразу после ответа.

Форма возможностей в `admin.html` не предлагает `permissions.ADMIN_ONLY`
(`ussd`, `remote_screen`, `manage`) для агентов: `permissions.may()` откажет в
любом случае, и выданная галочка была бы ложью.

`POST /admin/users/{id}/capabilities` обязан привести `allowed` к настоящему
`bool` **до** вызова `permissions.set_capability`: закреплённая реализация
приводит значение по истинности, поэтому строка `"false"` из формы сохранилась
бы как `1`, и «забрать функцию» превратилось бы в «выдать функцию» — измерено:
`set_capability(conn, 2, "listen", "false")` даёт `may() == True`. Приводите
явно: `allowed is True or str(allowed).strip().lower() in ("1", "true", "on", "yes")`.

Если целевой пользователь не админ, а `capability` входит в
`permissions.ADMIN_ONLY`, эндпойнт отвечает 400: `permissions.may()` всё равно
откажет, и молча сохранённая строка только вводила бы администратора в
заблуждение.

В `app/main.py`, в `create_app`:

```python
    from . import admin_api
    app.include_router(admin_api.router)
```

**Журнал действий показывает, кто и к кому (спецификация §8.3).** Журнал определён
как «кто, на какую линию, что сделал», поэтому страница обязана показывать и
субъекта, и объект. `audit_log` и `GET /admin/audit` уже несут `user_id` и
`telegram_id`, но таблица в `admin.html` их не выводит, а `_summary` теряет
целевого агента у двух действий (`user_grants`, `user_capability`). Добавьте в
таблицу журнала колонку **«Кто»** (`telegram_id`, а если его нет — `user_id`) и
включите `user_id` цели в `detail` и в `_summary` для этих двух действий, чтобы
строка читалась как «кто → кому → что». Данные менять не нужно — только шаблон
и `_summary`.

**Лимит попыток и экспоненциальная задержка (спецификация §8.3).** Код привязки —
шесть цифр на десять минут, то есть 10⁶ значений, которые без ограничения
скорости перебираются за время жизни кода. fail2ban из Task 17 ловит перебор по
логам Caddy, но спецификация требует защиты и в самом приложении: «в самом
приложении — лимит попыток и экспоненциальная задержка». Реализуйте это в новом
`app/limiter.py` и подключите к `POST /agent/pair` (Task 12 — эндпойнт, который
код потребляет). Вход через Telegram не перебирается: подпись — HMAC на токене
бота, поэтому лимитер ставится на единственный перебираемый секрет системы.

1. **Состояние живёт в экземпляре приложения** (`app.state`), а не в модуле:
   каждый вызов `create_app` получает свой лимитер — тесты изолированы, а
   перезапуск процесса сбрасывает окно.
2. **Считаются только неудачные попытки**; успешная попытка окно очищает.
   Проверка лимита стоит **до** любой работы с БД.
3. **Окно — 10 минут, порог — 5 неудач.** На шестой попытке в том же окне ответ
   `429` с заголовком `Retry-After` (секунды до выхода самой старой неудачи из
   окна). Тело ответа одинаково независимо от того, существует код или нет, —
   иначе лимитер сам становится оракулом.
4. **Экспоненциальная задержка:** перед ответом на неудачную попытку
   `await asyncio.sleep(min(2 ** (неудач - 1) / 4, 30))` — то есть 0,25 / 0,5 /
   1 / 2 / 4 секунды на первых пяти неудачах. Успешная попытка не задерживается.
   Задержка — второй эшелон: основная защита — порог, поэтому шкала выбрана так,
   чтобы тест лимитера не занимал полминуты.
5. **Код привязки от неудачных попыток не сгорает** — закреплённый тест Task 12
   `test_a_refused_probe_does_not_burn_the_code` требует, чтобы отказной перебор
   не мешал настоящему телефону привязаться. Лимитер ограничивает скорость, а не
   валидность кода.
6. **Ниже порога поведение `POST /agent/pair` не меняется:** тот же 400 и то же
   тело, что раньше (закреплённый тест сравнивает ответы на живой и мёртвый код).
7. **Счётчик — на адрес клиента, а не один на приложение.** `/agent/pair` публичен
   и сессии не требует: при одном общем счётчике любой анонимный клиент пятью
   неудачными попытками блокирует привязку **всему парку**, а снять блокировку
   из приложения нечем — `clear()` срабатывает только при успешной привязке,
   которая во время блокировки невозможна. Ключ — `request.client.host`;
   заблокированный адрес не блокирует другой адрес. Корзины без неудач в окне
   удаляются, чтобы память не росла под потоком разных адресов. За обратным
   прокси `request.client.host` — это адрес самого Caddy, поэтому Task 17
   запускает uvicorn с доверием к прокси: без этого ключ схлопнется обратно в
   один общий, и блокировка парка вернётся.

- [ ] **Step 4: Убедиться, что тест проходит**

Run: `python3 -m pytest tests/test_admin_api.py tests/test_agent_api.py -v`
Expected: 3 закреплённых теста Task 16 зелёные; добавленные ранее — тоже. После
этой правки в `tests/test_admin_api.py` не меньше двух новых тестов (колонка
«Кто» в журнале; целевой агент в `_summary` для `user_capability`), в
`tests/test_agent_api.py` — четыре новых теста на лимитер: пять неудач подряд
дают на шестой `429` с `Retry-After`; успешная попытка очищает окно; задержка
неудачной попытки не меньше ожидаемой (меряется `time.monotonic()`); неудачная
попытка не сжигает код. Полный набор — **85 passed**.

После правки на адрес клиента (пункт 7) — ещё один тест: заблокированный адрес
не блокирует другой адрес. Полный набор — **86 passed**.

Новые тесты пишутся **до** реализации (TDD, Global Constraints) и должны падать
по правильной причине.

- [ ] **Step 5: Закоммитить**

Раунд 1 (журнал и лимитер) уже закоммичен как
`fix: админка — журнал показывает кто и к кому; лимит попыток привязки`.
Раунд 2 (счётчик на адрес клиента, пункт 7) коммитится отдельно:

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/limiter.py app/agent_api.py app/main.py tests/test_agent_api.py
git commit -m "fix: лимит попыток привязки — счётчик на адрес клиента"
```

---

### Task 17: Развёртывание

**Files:**
- Create: `~/Desktop/Minimax/fleet-console/deploy/Dockerfile`
- Create: `~/Desktop/Minimax/fleet-console/deploy/docker-compose.yml`
- Create: `~/Desktop/Minimax/fleet-console/deploy/Caddyfile`
- Create: `~/Desktop/Minimax/fleet-console/deploy/fail2ban/filter.conf`
- Create: `~/Desktop/Minimax/fleet-console/deploy/fail2ban/jail.conf`
- Create: `~/Desktop/Minimax/fleet-console/README.md`

**Interfaces:**
- Produces: `docker compose up -d` на VPS; домен с TLS от Caddy; fail2ban на
  хосте, смотрящий в логи Caddy.
- Требование к `filter.conf` и `jail.conf`: правило должно ловить **и**
  неудачные попытки входа (`POST /auth/telegram`), **и** неудачные попытки
  привязки (`POST /agent/pair` с ответом 400). Код привязки — шесть цифр в
  окне десять минут (спецификация §8.3), поэтому перебор без ограничения
  скорости — реальная атака: панель отвечает на любую неудачу одинаковым 400
  (Task 12), но это не мешает перебирать. `jail.conf` обязан банить IP после
  пяти неудач за десять минут на час. В `Caddyfile` доступ должен логироваться
  в файл, который читает jail: без `log` фильтр не увидит ни одного запроса.
  На `POST /agent/pair` правило ловит **и 400, и 429**: когда срабатывает
  лимитер из Task 16, дальнейшие попытки отвечают 429, и фильтр, настроенный
  только на 400, перестаёт видеть атаку — крайняя защита молча отключается
  ровно в тот момент, когда она нужна.
  Правило не должно обходиться кодированием пути. Caddy пишет в журнал сырой
  URI, а uvicorn декодирует путь до маршрутизации, поэтому `POST
  /%61gent/%70air` доходит до того же обработчика и отвечает 400/429, а
  регулярка, привязанная к буквальному пути, его не видит: счётчик jail не
  сдвигается никогда, и бан не наступает по желанию атакующего. Каждый символ
  пути в обоих правилах должен совпадать либо с буквальной буквой, либо с
  любым `%XX` (в файле конфигурации `%` удваивается). Закодированный слэш
  `%2F`/`%2f` тоже считается разделителем — его уже разбирали, он остаётся.
- Требование к `docker-compose.yml`: **порт `app` наружу не публикуется** — на
  хосте слушают только 80/443 у Caddy, а приложение доступно лишь внутри сети
  compose. Сервис `app` запускает uvicorn с `--proxy-headers` и
  `--forwarded-allow-ips=<адрес контейнера caddy>`, **а не с `*`**. Тогда
  `request.client.host` в лимитере попыток привязки (Task 16, пункт 7) —
  настоящий адрес клиента. Почему не `*`: при `always_trust` uvicorn берёт
  **первую** запись `X-Forwarded-For`
  (`uvicorn/middleware/proxy_headers.py`, `get_trusted_client_address`), то есть
  ту, что прислал клиент, если прокси дописывает адрес в конец. Caddy по
  умолчанию игнорирует входящие `X-Forwarded-*` и пишет свои, но это перестаёт
  быть верным, как только перед ним появится CDN или в Caddyfile настроят
  `trusted_proxies` — и защита молча исчезнет. При ограниченном списке uvicorn
  идёт с конца и возвращает первую недоверенную запись, то есть настоящего
  клиента, в обоих случаях. Чтобы адрес был известен заранее, сеть compose
  задаётся явной подсетью, а сервис `caddy` получает статический
  `ipv4_address`; выбранные подсеть и адрес запишите в README.

- [ ] **Step 1: Написать инструкцию развёртывания в README**

```markdown
# Панель парка шлюзов

## На VPS

1. Скопируйте репозиторий целиком в `/opt/fleet/` и запустите
   `cd /opt/fleet && docker compose -f deploy/docker-compose.yml up -d`.
   Контекст сборки — корень репозитория, поэтому `deploy/` должен лежать внутри
   него: одного `docker-compose.yml` недостаточно.
2. `deploy/.env` (рядом с `docker-compose.yml`): `FLEET_BOT_TOKEN`,
   `FLEET_SECRET_KEY`, `FLEET_BOOTSTRAP_TELEGRAM_ID`,
   `FLEET_BOT_NAME=<имя бота без @>`,
   `FLEET_BASE_URL=https://<домен>`.
   Без `FLEET_BOT_NAME` виджет входа на `/login` не рисуется: имя бота
   подставляется в `data-telegram-login`, и с пустым значением кнопки нет.
3. DNS: A-запись домена на IP сервера. Caddy сам берёт сертификат. В
   @BotFather отправьте `/setdomain` и укажите домен панели: без привязки
   домена к боту виджет входа не работает
   (https://core.telegram.org/widgets/login-legacy, «Linking your domain to
   the bot»). Виджет архивный: бот должен оставаться на старом виджете —
   после переключения бота на «Telegram Login» (OpenID Connect) старый
   виджет показывает «Bot domain invalid» и вход не работает. Имя в
   `FLEET_BOT_NAME` обязано совпадать с `username` бота, чей токен лежит в
   `FLEET_BOT_TOKEN`.
4. fail2ban: `cp deploy/fail2ban/filter.conf /etc/fail2ban/filter.d/fleet.conf && cp deploy/fail2ban/jail.conf /etc/fail2ban/jail.d/fleet.conf && systemctl reload fail2ban`
   — файлы копируются поимённо: `*.conf` утащил бы `jail.conf` в `filter.d/`.
5. Бэкап раз в день на **внешний** VPS, не на тот же (спецификация §10):
   `sqlite3 data/fleet.db ".backup /var/backups/fleet-$(date +%F).db"`, затем
   `rsync -a /var/backups/fleet-$(date +%F).db user@<внешний-VPS>:/var/backups/fleet/`
   по cron раз в сутки. На хосте нужны `sqlite3` и `rsync`.
6. Порт приложения наружу не публикуется: на хосте слушают только 80/443 у
   Caddy. Контейнер `app` запускает uvicorn с `--proxy-headers
   --forwarded-allow-ips=<адрес контейнера caddy>` — именно адрес, а не `*`:
   при `*` uvicorn берёт первую запись `X-Forwarded-For`, то есть ту, что
   прислал клиент, если перед Caddy когда-нибудь появится CDN или в Caddyfile
   настроят `trusted_proxies`. Подсеть compose и статические адреса заданы в
   `deploy/docker-compose.yml`; если подсеть занята на VPS, поменяйте в этом
   файле четыре литерала: `subnet` в блоке `ipam`, `ipv4_address` у `caddy`,
   `ipv4_address` у `app` и `--forwarded-allow-ips` — статические адреса
   обязаны лежать внутри новой подсети, иначе Compose их не примет.

## На телефоне

Settings → Fleet panel → адрес панели → код привязки из админки → Pair.
```

- [ ] **Step 2: Проверить, что compose собирается**

Run: `cd ~/Desktop/Minimax/fleet-console && docker compose -f deploy/docker-compose.yml config`
Expected: конфигурация читается без ошибок; у сервиса `app` **нет опубликованных
портов**, а его команда содержит `--proxy-headers` и `--forwarded-allow-ips` с
адресом `caddy`, но не `*`.

- [ ] **Step 3: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add deploy/Dockerfile deploy/docker-compose.yml deploy/Caddyfile \
        deploy/fail2ban/filter.conf deploy/fail2ban/jail.conf README.md
git commit -m "feat: развёртывание — Docker, Caddy, fail2ban, инструкция"
```

**Раунд правок (добавлен 17.12.2026 — по инструкции нельзя развернуть работающую панель):**

README уже закоммичен, но развёртывание по нему не даёт работающего входа:

- в списке `deploy/.env` нет `FLEET_BOT_NAME` — без него виджет входа на
  `/login` не рисуется (проверено: `app/templates/login.html:7` подставляет
  `settings.bot_name`, а `app/config.py:15,39` даёт по умолчанию `""`);
- не сказано про `/setdomain` в @BotFather, без которого виджет не работает;
- не сказано, что виджет архивный: бот должен оставаться на старом виджете
  (после переключения бота на «Telegram Login» старый виджет показывает
  «Bot domain invalid»), а имя в `FLEET_BOT_NAME` обязано совпадать с
  `username` бота из `FLEET_BOT_TOKEN`;
- «поменяйте её в двух местах» неверно: в `deploy/docker-compose.yml` четыре
  литерала (`subnet`, `ipv4_address` у `caddy`, `ipv4_address` у `app`,
  `--forwarded-allow-ips`), и статические адреса обязаны лежать внутри новой
  подсети.

Что сделать: привести README к тексту выше (пункты 2, 3 и 6), а комментарий у
`ipam` в `deploy/docker-compose.yml` — к тому же перечню (в файле адреса
стоят **выше** блока `ipam`, слово «ниже» там неверно). Фильтр fail2ban не
трогать: маршрут входа остаётся `POST /auth/telegram`.

```bash
cd ~/Desktop/Minimax/fleet-console
git add README.md deploy/docker-compose.yml
git commit -m "fix: развёртывание — инструкция привязки домена и имени бота"
```

**Раунд правок 1 (добавлен 17.12.2026 — по итогам ревью):**

1. **Фильтр обходится одним закодированным байтом в пути.** `POST
   /%61gent/%70air` доходит до того же обработчика и отвечает 400/429, но
   регулярка, привязанная к буквальному пути, его не видит: счётчик jail не
   сдвигается никогда, и бан не наступает по желанию атакующего. Требование
   «ловить 400 и 429 на `/agent/pair`» выполнено не полностью. Исправить в
   обоих правилах `deploy/fail2ban/filter.conf`: каждый символ пути совпадает
   либо с буквальной буквой, либо с любым `%XX`; `%` в файле конфигурации
   удваивается. Проверить настоящим `fail2ban-regex` на строках журнала с
   буквальным путём, с `%2F`/`%2f` и с полностью закодированным путём — все
   три должны совпасть, а посторонний путь с 400 — нет.
2. **Инструкция бэкапа расходится со спецификацией §10.** Текст был закреплён
   брифом, решение принято в пользу спецификации: копия на тот же VPS не
   защищает ни от потери диска, ни от компрометации хоста. Пункт 5 README
   привести к тексту выше.

```bash
cd ~/Desktop/Minimax/fleet-console
git add README.md deploy/fail2ban/filter.conf
git commit -m "fix: развёртывание — фильтр не обходится кодированием пути; бэкап на внешний VPS"
```

---

### Task 18: Сквозная проверка на телефоне

**Files:**
- Modify: `docs/VOICE_BRIDGE.md` (раздел о панели)

**Interfaces:**
- Produces: раздел «Панель парка» в документации.

- [ ] **Step 1: Собрать и поставить приложение**

```bash
cd ~/Desktop/Minimax/gsm2sip
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export ANDROID_HOME="$HOME/Library/Android/sdk"; export PATH="$JAVA_HOME/bin:$PATH"
# Полная очистка, а не rm -rf отдельных intermediates: внешний процесс
# дублирует файлы в app/build (копии вида `card_bg 2.xml`), и следующая сборка
# падает на :app:parseDebugLocalResources. Лечит только clean.
./gradlew clean
./gradlew testDebugUnitTest assembleRelease --no-daemon
SKIP_INSTALL=1 ./build.sh release
```

Ожидание: все тесты зелёные, APK собран.

- [ ] **Step 2: Поднять панель локально и проверить вручную**

```bash
cd ~/Desktop/Minimax/fleet-console
FLEET_BOT_TOKEN=test FLEET_SECRET_KEY=dev-secret FLEET_BOOTSTRAP_TELEGRAM_ID=1 \
  FLEET_BOT_NAME=fleet_test_bot .venv/bin/uvicorn app.main:create_app --factory --port 8080
```

Проверить: `/login` отдаёт страницу, `/` требует входа, `POST /auth/telegram`
с корректной подписью пускает в панель.

- [ ] **Step 3: Проверить на телефоне**

На Cubot: установить APK, открыть Settings → Fleet panel, вписать адрес панели,
взять код привязки в админке, нажать Pair. Через минуту карточка линии должна
появиться на дашборде: имя, заряд, SIM, SIP-точка.

- [ ] **Step 4: Документация**

В `docs/VOICE_BRIDGE.md` добавить раздел «Панель парка шлюзов»: что это, как
привязать телефон, как выдать доступ агенту, как забрать функцию, как
послушать разговор (этап 2).

- [ ] **Step 5: Закоммитить**

```bash
cd ~/Desktop/Minimax/gsm2sip
git add docs/VOICE_BRIDGE.md
git commit -m "docs: панель парка шлюзов"
```

---

## Что дальше

Этапы 2 и 3 — отдельные планы, каждый со своим документом в
`docs/superpowers/plans/`: их код опирается на готовые интерфейсы агента
(`FleetCommand.ListenStart`, `FleetCommand.CaptureFrame`, поток `channel=audio`
и `channel=screen`), которые появляются в Task 8 и Task 12 этого плана.

* **Этап 2 — прослушка.** Агент отдаёт копию аудио вниз (микс «GSM-downlink +
голос SIP-агента»), µ-law 8 кГц; панель раздаёт это в браузер через SSE.
* **Этап 3 — удалённый экран.** Агент снимает кадр (`screencap` → JPEG) и
  выполняет команды ввода (`input tap/swipe/text`); доступно только админу.
