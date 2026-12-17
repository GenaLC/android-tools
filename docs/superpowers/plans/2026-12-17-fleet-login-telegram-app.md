# Панель управления парком шлюзов — вход через приложение Telegram

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** заменить веб-виджет входа на подтверждение в приложении Telegram: панель показывает код, глубокую ссылку и QR-код, пользователь нажимает Start в чате с ботом, панель выдаёт сессию. Браузер ни на одном шаге не обращается к Telegram и не требует сессии Telegram.

**Architecture:** браузер говорит только с панелью: `POST /auth/telegram/start` выдаёт код и кладёт его в подписанную HttpOnly-cookie, `GET /auth/telegram/status` сообщает состояние. Подтверждение приходит от Telegram на публичный `POST /bot/webhook`, защищённый секретом в заголовке; вебхук пишет подтверждение в память процесса и отвечает пользователю в чат. Сессия выдаётся в момент, когда браузер забирает подтверждение, — тогда же вызывается `find_or_create_user`.

**Tech Stack:** Python 3.12, FastAPI, itsdangerous, Jinja2, pytest + httpx (тесты), `urllib.request` для Bot API, `segno==1.6.6` для QR-кода.

## Global Constraints

- Спецификация: `docs/superpowers/specs/2026-12-17-fleet-login-telegram-app-design.md`. Расхождение с ней — повод остановиться и спросить, а не додумывать.
- Панель — русский UI. Сообщения бота — тоже по-русски, тексты зафиксированы в спецификации §5.
- TDD: сначала падающий тест, потом реализация. Тест обязан падать по нужной причине (ожидаемый вывод указан в шаге).
- Коммиты подписываются `GenaLC <genadiyromanov02@gmail.com>`: в командах коммита стоят явные `-c user.name=… -c user.email=…`. Имя пользователя машины не появляется в коммитах, метаданных и артефактах.
- **Ничего не пушить.** Ни в одном репозитории. Remote не добавлять.
- **33 untracked-файла пользователя в `gsm2sip` не трогать**: не добавлять в индекс, не удалять, не коммитить.
- Пути: панель — `~/Desktop/Minimax/fleet-console` (ветка `feature/telegram-app-login`, ответвлена от `main` на `a8c8245`); документы и журнал SDD — `~/Desktop/Minimax/gsm2sip` (ветка `feature/cubot-gsm-gateway`).
- После чистого финального ревью ветка `feature/telegram-app-login` вливается в `main` (fast-forward). Пуш — только по решению заказчика.
- Секреты: токен бота не выводить в чат, в журнал, в тесты и в сообщения об ошибках.
- Новая рантайм-зависимость панели — ровно одна: `segno==1.6.6` (Task 4). Больше ничего не добавлять.
- В @BotFather ничего не менять: бот остаётся на архивном виджете, на вход это больше не влияет.
- Панель не трогает FreePBX и диалпланы.
- Тесты панели запускаются из корня панели: `.venv/bin/python -m pytest tests -q`. Ожидаемое число тестов указано в каждой задаче.
- Временные файлы — только в `~/Desktop/Minimax/gsm2sip/.superpowers/sdd/2026-12-17-fleet-login-telegram-app/`. Внутрь репозитория панели ничего временного не писать.

### Что проверено заранее

| Что | Как проверено |
|---|---|
| `segno.svg_inline` отдаёт строку, пригодную для вставки в HTML | отдельное окружение, `segno==1.6.6`: `segno.make(url).svg_inline(scale=6, border=2, dark="#111418", light="#ffffff")` → строка 1570 символов, начинается с `<svg width="198" height="198" class="segno">`, без `xmlns` |
| `segno` не тянет зависимостей | PyPI: `requires_dist` пуст для Python ≥ 3.10 |
| `verify_telegram_hash` и `auth_date_is_fresh` больше нигде не нужны | поиск по панели: только `app/auth.py` и `tests/test_auth.py` |
| В `tests/test_auth.py` 17 тестов: 5 останутся, 12 уйдут вместе с виджетом | чтение файла |
| Удалённая cookie до клиента не доходит | `TestClient`: `delete_cookie("x")` → `client.cookies.get("x") is None`, следующий запрос приходит без неё |
| Один воркер uvicorn — коды можно держать в памяти | `deploy/docker-compose.yml`: в `command` нет `--workers` |
| Тесты панели работают на реальном времени, без подмены часов | `tests/test_agent_api.py` использует `time.monotonic()`; `PendingLogins` проверяется так же, малым TTL |
| Правило fail2ban на `/agent/telegram` — мёртвое | такого маршрута в `app/` нет; правило безвредно, не трогаем |

---

### Task 1: Хранилище ожидающих входов

**Files:**
- Create: `app/logins.py`
- Test: `tests/test_logins.py`

**Interfaces:**
- Consumes: только стандартная библиотека.
- Produces: `PendingLogins(ttl_sec=TTL_SEC, per_address_limit=PER_ADDRESS_LIMIT, max_entries=MAX_ENTRIES)`; `create(address: str) -> str` (бросает `TooManyLogins`); `confirm(code: str, telegram_id: str, username: str, first_name: str) -> str` — одно из `"confirmed"`, `"already"`, `"expired"`, `"unknown"`; пустой `telegram_id` отвечает `"unknown"` и запись не трогает; `state(code: str) -> str` — `"pending"`, `"confirmed"` или `"unknown"`; `claim(code: str) -> dict | None` с ключами `telegram_id`, `username`, `first_name`; `discard(code: str) -> None`; исключение `TooManyLogins`; константы `TTL_SEC = 300.0`, `PER_ADDRESS_LIMIT = 8`, `MAX_ENTRIES = 256`, `ALPHABET`, `CODE_LENGTH = 8`.

- [ ] **Step 1: Написать падающие тесты**

Создать `tests/test_logins.py`:

```python
import time

import pytest

from app.logins import ALPHABET, CODE_LENGTH, PendingLogins, TooManyLogins


def test_a_new_code_is_pending_and_looks_random():
    logins = PendingLogins()
    code = logins.create("10.0.0.1")
    assert len(code) == CODE_LENGTH
    assert set(code) <= set(ALPHABET)
    assert logins.state(code) == "pending"
    assert logins.create("10.0.0.1") != code


def test_a_confirmed_code_can_be_claimed_once():
    logins = PendingLogins()
    code = logins.create("10.0.0.1")
    assert logins.confirm(code, "42", "ivan", "Иван") == "confirmed"
    assert logins.state(code) == "confirmed"
    assert logins.claim(code) == {
        "telegram_id": "42", "username": "ivan", "first_name": "Иван"}
    # Одноразовый: второй раз забрать нечего.
    assert logins.claim(code) is None
    assert logins.state(code) == "unknown"


def test_a_pending_code_is_not_consumed_by_a_claim():
    logins = PendingLogins()
    code = logins.create("10.0.0.1")
    assert logins.claim(code) is None
    assert logins.state(code) == "pending"


def test_an_unknown_code_is_refused():
    logins = PendingLogins()
    assert logins.state("ZZZZZZZZ") == "unknown"
    assert logins.confirm("ZZZZZZZZ", "42", "ivan", "Иван") == "unknown"
    assert logins.claim("ZZZZZZZZ") is None


def test_an_expired_code_is_forgotten():
    logins = PendingLogins(ttl_sec=0.01)
    code = logins.create("10.0.0.1")
    time.sleep(0.02)
    assert logins.state(code) == "unknown"
    assert logins.confirm(code, "42", "ivan", "Иван") == "unknown"


def test_a_repeated_confirmation_by_the_same_account_is_idempotent():
    logins = PendingLogins()
    code = logins.create("10.0.0.1")
    assert logins.confirm(code, "42", "ivan", "Иван") == "confirmed"
    assert logins.confirm(code, "42", "ivan", "Иван") == "already"


def test_a_confirmed_code_cannot_be_taken_over_by_another_account():
    logins = PendingLogins()
    code = logins.create("10.0.0.1")
    logins.confirm(code, "42", "ivan", "Иван")
    assert logins.confirm(code, "43", "petr", "Пётр") == "expired"
    assert logins.state(code) == "confirmed"


def test_an_address_may_not_hold_more_than_the_limit():
    logins = PendingLogins(per_address_limit=2)
    logins.create("10.0.0.1")
    logins.create("10.0.0.1")
    with pytest.raises(TooManyLogins):
        logins.create("10.0.0.1")
    # Чужой адрес от перебора одного не страдает.
    assert logins.create("10.0.0.2")


def test_the_oldest_entry_is_evicted_when_the_store_is_full():
    logins = PendingLogins(max_entries=2)
    first = logins.create("10.0.0.1")
    second = logins.create("10.0.0.2")
    third = logins.create("10.0.0.3")
    assert logins.state(first) == "unknown"
    assert logins.state(second) == "pending"
    assert logins.state(third) == "pending"


def test_a_discarded_code_is_gone():
    logins = PendingLogins()
    code = logins.create("10.0.0.1")
    logins.discard(code)
    assert logins.state(code) == "unknown"


def test_a_confirmation_without_an_account_is_refused():
    logins = PendingLogins()
    code = logins.create("10.0.0.1")
    assert logins.confirm(code, "", "ivan", "Иван") == "unknown"
    assert logins.state(code) == "pending"
    assert logins.claim(code) is None
    # Пустая попытка код не съедает: его можно подтвердить по-настоящему.
    assert logins.confirm(code, "42", "ivan", "Иван") == "confirmed"
```

- [ ] **Step 2: Запустить тесты и убедиться, что они падают**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests/test_logins.py -q
```

Ожидание: ошибка сбора — `ModuleNotFoundError: No module named 'app.logins'`.

- [ ] **Step 3: Реализовать хранилище**

Создать `app/logins.py`:

```python
"""Ожидающие входы через приложение Telegram.

Вход подтверждается в приложении: панель показывает код и глубокую ссылку на
бота, пользователь нажимает Start, Telegram присылает обновление с кодом, и
браузер забирает подтверждение.  Записи живут в памяти процесса: их сотни,
они одноразовые и на пять минут, а перезапуск посреди входа безопасен —
пользователь просто начнёт заново.
"""

import secrets
import threading
import time

# Срок жизни кода; столько же живёт cookie, которая его несёт.
TTL_SEC = 300.0

# Сколько живых кодов может быть у одного адреса клиента.
PER_ADDRESS_LIMIT = 8

# Сколько записей держим всего; при переполнении уходит самая старая.
MAX_ENTRIES = 256

# Алфавит без похожих символов (нет I, O, 0, 1): 32 символа, 8 знаков ≈ 40 бит.
# Подходит под ограничение Telegram на параметр `start` — A-Z, a-z, 0-9, _ и -.
ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
CODE_LENGTH = 8


class TooManyLogins(Exception):
    """У адреса уже максимум живых кодов."""


class _Entry:
    __slots__ = ("address", "created_at", "telegram_id", "username", "first_name")

    def __init__(self, address: str, created_at: float):
        self.address = address
        self.created_at = created_at
        self.telegram_id = ""
        self.username = ""
        self.first_name = ""

    @property
    def confirmed(self) -> bool:
        return bool(self.telegram_id)


class PendingLogins:
    """Коды входа и то, кто их подтвердил."""

    def __init__(self, ttl_sec: float = TTL_SEC,
                 per_address_limit: int = PER_ADDRESS_LIMIT,
                 max_entries: int = MAX_ENTRIES):
        self._ttl = ttl_sec
        self._per_address = per_address_limit
        self._max_entries = max_entries
        self._lock = threading.Lock()
        self._entries: dict[str, _Entry] = {}

    def _sweep(self, now: float) -> None:
        """Забыть коды, чей срок вышел."""
        for code in [c for c, e in self._entries.items()
                     if now - e.created_at >= self._ttl]:
            del self._entries[code]

    def create(self, address: str) -> str:
        """Новый код для адреса; `TooManyLogins`, если адрес уже на пределе."""
        now = time.monotonic()
        with self._lock:
            self._sweep(now)
            live = sum(1 for e in self._entries.values() if e.address == address)
            if live >= self._per_address:
                raise TooManyLogins()
            # Словарь помнит порядок вставки, а записи никогда не переписываются:
            # самый старый код — первый в нём.
            while len(self._entries) >= self._max_entries:
                del self._entries[next(iter(self._entries))]
            code = "".join(secrets.choice(ALPHABET) for _ in range(CODE_LENGTH))
            self._entries[code] = _Entry(address, now)
            return code

    def confirm(self, code: str, telegram_id: str, username: str,
                first_name: str) -> str:
        """Записать, кто подтвердил код.

        `confirmed` — подтверждён сейчас; `already` — этот же Telegram id уже
        подтвердил его (Telegram может доставить обновление дважды); `expired` —
        код уже подтверждён другим аккаунтом; `unknown` — кода нет, он истёк или
        пришёл пустой идентификатор.
        """
        now = time.monotonic()
        with self._lock:
            self._sweep(now)
            entry = self._entries.get(code)
            if entry is None:
                return "unknown"
            if not telegram_id:
                # Пустой идентификатор подтверждением не считается: запись иначе
                # осталась бы «подтверждённой» без имени, а повторный вызов не
                # стал бы идемпотентным.
                return "unknown"
            if entry.confirmed:
                return "already" if entry.telegram_id == telegram_id else "expired"
            entry.telegram_id = telegram_id
            entry.username = username
            entry.first_name = first_name
            return "confirmed"

    def state(self, code: str) -> str:
        """`pending`, `confirmed` или `unknown` (кода нет или он истёк)."""
        now = time.monotonic()
        with self._lock:
            self._sweep(now)
            entry = self._entries.get(code)
            if entry is None:
                return "unknown"
            return "confirmed" if entry.confirmed else "pending"

    def claim(self, code: str) -> dict | None:
        """Забрать подтверждённую запись и удалить её.

        `None` — кода нет, он истёк или ещё не подтверждён; неподтверждённый
        код при этом остаётся в хранилище.
        """
        now = time.monotonic()
        with self._lock:
            self._sweep(now)
            entry = self._entries.get(code)
            if entry is None or not entry.confirmed:
                return None
            del self._entries[code]
            return {"telegram_id": entry.telegram_id,
                    "username": entry.username,
                    "first_name": entry.first_name}

    def discard(self, code: str) -> None:
        """Забыть код: браузер начал новый вход, старый больше не нужен."""
        with self._lock:
            self._entries.pop(code, None)
```

- [ ] **Step 4: Запустить тесты и убедиться, что они проходят**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests/test_logins.py -q
```

Ожидание: `11 passed`.

- [ ] **Step 5: Прогнать весь набор**

```bash
.venv/bin/python -m pytest tests -q
```

Ожидание: `137 passed` (126 было, 11 новых).

- [ ] **Step 6: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/logins.py tests/test_logins.py
git -c user.name="GenaLC" -c user.email="genadiyromanov02@gmail.com" \
    commit -m "feat: хранилище ожидающих входов"
```

---

### Task 2: Клиент Bot API и секрет вебхука

**Files:**
- Create: `app/telegram.py`
- Test: `tests/test_telegram.py`

**Interfaces:**
- Consumes: только стандартная библиотека.
- Produces: `webhook_secret(secret_key: str) -> str` (hex, 64 символа); `set_webhook(bot_token: str, url: str, secret_token: str) -> None`; `send_message(bot_token: str, chat_id, text: str) -> None`; исключение `TelegramError` — сообщение не содержит токен; любой сбой сети или ответа, включая обрыв тела (`http.client.HTTPException`), приводится к `TelegramError`; константы `API_ROOT`, `TIMEOUT_SEC`.

- [ ] **Step 1: Написать падающие тесты**

Создать `tests/test_telegram.py`:

```python
import http.client
import json
import urllib.error

import pytest

from app import telegram


class _Response:
    def __init__(self, payload):
        self._payload = json.dumps(payload).encode()

    def read(self):
        return self._payload

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


def _capture(monkeypatch, payload=None, error=None):
    """Подменить сеть и вернуть список записанных запросов."""
    calls = []

    def fake_urlopen(request, timeout=None):
        calls.append({"url": request.full_url,
                      "body": json.loads(request.data),
                      "timeout": timeout})
        if error is not None:
            raise error
        return _Response(payload if payload is not None
                         else {"ok": True, "result": True})

    monkeypatch.setattr(telegram.urllib.request, "urlopen", fake_urlopen)
    return calls


def test_the_webhook_secret_is_derived_from_the_session_key():
    secret = telegram.webhook_secret("key")
    assert len(secret) == 64
    assert secret == telegram.webhook_secret("key")
    assert secret != telegram.webhook_secret("another key")


def test_set_webhook_sends_the_url_and_the_secret(monkeypatch):
    calls = _capture(monkeypatch)
    telegram.set_webhook("token", "https://panel.example/bot/webhook", "s3cret")
    assert len(calls) == 1
    assert calls[0]["url"] == "https://api.telegram.org/bottoken/setWebhook"
    assert calls[0]["body"] == {
        "url": "https://panel.example/bot/webhook",
        "secret_token": "s3cret",
        "allowed_updates": ["message"],
    }
    assert calls[0]["timeout"] == telegram.TIMEOUT_SEC


def test_send_message_sends_the_chat_and_the_text(monkeypatch):
    calls = _capture(monkeypatch)
    telegram.send_message("token", 42, "Вход подтверждён")
    assert calls[0]["url"] == "https://api.telegram.org/bottoken/sendMessage"
    assert calls[0]["body"] == {"chat_id": 42, "text": "Вход подтверждён"}


def test_an_http_error_does_not_leak_the_token(monkeypatch):
    error = urllib.error.HTTPError(
        "https://api.telegram.org/bottoken/sendMessage", 400, "Bad Request",
        {}, None)
    _capture(monkeypatch, error=error)
    with pytest.raises(telegram.TelegramError) as exc:
        telegram.send_message("token", 42, "текст")
    assert "token" not in str(exc.value)
    assert "400" in str(exc.value)


def test_a_refusal_from_telegram_is_an_error(monkeypatch):
    _capture(monkeypatch, payload={"ok": False, "description": "chat not found"})
    with pytest.raises(telegram.TelegramError) as exc:
        telegram.send_message("token", 42, "текст")
    assert "chat not found" in str(exc.value)
    assert "token" not in str(exc.value)


def test_a_broken_response_is_an_error(monkeypatch):
    _capture(monkeypatch, error=http.client.IncompleteRead(b"", 10))
    with pytest.raises(telegram.TelegramError) as exc:
        telegram.send_message("token", 42, "текст")
    assert "IncompleteRead" in str(exc.value)
    assert "token" not in str(exc.value)
```

- [ ] **Step 2: Запустить тесты и убедиться, что они падают**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests/test_telegram.py -q
```

Ожидание: ошибка сбора — `ModuleNotFoundError: No module named 'app.telegram'`.

- [ ] **Step 3: Реализовать клиент**

Создать `app/telegram.py`:

```python
"""Клиент Telegram Bot API: вебхук и ответы в чат.

Токен бота подставляется в адрес запроса и не попадает ни в одно сообщение об
ошибке: `TelegramError` несёт только имя метода и причину.  Сеть — стандартная
библиотека: панели хватает двух вызовов, и новая зависимость ради них не нужна.
"""

import hashlib
import hmac
import http.client
import json
import logging
import urllib.error
import urllib.request

log = logging.getLogger(__name__)

API_ROOT = "https://api.telegram.org"
TIMEOUT_SEC = 5.0

# Секрет вебхука выводится из ключа сессий: отдельная переменная окружения не
# нужна, а утечка одного ключа и так позволяет подделывать сессии.
_SECRET_SALT = b"telegram-webhook"


class TelegramError(Exception):
    """Сбой вызова Bot API."""


def webhook_secret(secret_key: str) -> str:
    """Секрет, который Telegram присылает в заголовке вебхука."""
    return hmac.new(secret_key.encode(), _SECRET_SALT, hashlib.sha256).hexdigest()


def _call(bot_token: str, method: str, payload: dict) -> dict:
    """Вызвать метод Bot API и вернуть `result`."""
    request = urllib.request.Request(
        f"{API_ROOT}/bot{bot_token}/{method}",
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT_SEC) as response:
            body = json.loads(response.read())
    except urllib.error.HTTPError as exc:
        # `from None`: исходная ошибка держит адрес запроса с токеном.
        raise TelegramError(f"{method}: HTTP {exc.code}") from None
    except (urllib.error.URLError, OSError, ValueError,
            http.client.HTTPException) as exc:
        # `http.client.HTTPException` — обрыв тела ответа; в OSError не входит.
        raise TelegramError(f"{method}: {type(exc).__name__}") from None
    if not isinstance(body, dict):
        raise TelegramError(f"{method}: not an object")
    if not body.get("ok"):
        raise TelegramError(f"{method}: {body.get('description', 'not ok')}")
    return body.get("result", {})


def set_webhook(bot_token: str, url: str, secret_token: str) -> None:
    """Сказать Telegram, куда присылать обновления."""
    _call(bot_token, "setWebhook", {
        "url": url,
        "secret_token": secret_token,
        "allowed_updates": ["message"],
    })


def send_message(bot_token: str, chat_id, text: str) -> None:
    """Ответить пользователю в чате."""
    _call(bot_token, "sendMessage", {"chat_id": chat_id, "text": text})
```

- [ ] **Step 4: Запустить тесты и убедиться, что они проходят**

```bash
.venv/bin/python -m pytest tests/test_telegram.py -q
```

Ожидание: `6 passed`.

- [ ] **Step 5: Прогнать весь набор**

```bash
.venv/bin/python -m pytest tests -q
```

Ожидание: `143 passed`.

- [ ] **Step 6: Закоммитить**

```bash
git add app/telegram.py tests/test_telegram.py
git -c user.name="GenaLC" -c user.email="genadiyromanov02@gmail.com" \
    commit -m "feat: клиент Bot API и секрет вебхука"
```

---

### Task 3: Вебхук и его регистрация

**Files:**
- Create: `app/bot_api.py`
- Modify: `app/main.py`
- Modify: `tests/conftest.py`
- Test: `tests/test_bot_api.py`

**Interfaces:**
- Consumes: `app.logins.PendingLogins` (Task 1), `app.telegram` (Task 2).
- Produces: маршрут `POST /bot/webhook`; `app.state.logins`; регистрация вебхука при старте приложения, если `FLEET_BASE_URL` начинается с `https://`.

- [ ] **Step 1: Написать падающие тесты**

Создать `tests/test_bot_api.py`:

```python
from fastapi.testclient import TestClient

from app import telegram
from conftest import _app


def _client(tmp_path, monkeypatch):
    """Панель и записанные ответы бота вместо сети."""
    app, conn = _app(tmp_path)
    sent = []

    def fake_send(token, chat_id, text):
        sent.append({"chat_id": chat_id, "text": text})

    monkeypatch.setattr(telegram, "send_message", fake_send)
    return TestClient(app), app, sent


def _update(text, chat_type="private", sender_id=42, username="ivan",
            first_name="Иван"):
    return {
        "update_id": 1,
        "message": {
            "message_id": 7,
            "chat": {"id": 555, "type": chat_type},
            "from": {"id": sender_id, "username": username,
                     "first_name": first_name},
            "text": text,
        },
    }


def _post(client, app, update):
    return client.post(
        "/bot/webhook", json=update,
        headers={"X-Telegram-Bot-Api-Secret-Token":
                 telegram.webhook_secret(app.state.settings.secret_key)})


def test_a_request_without_the_secret_is_refused(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    code = app.state.logins.create("10.0.0.1")
    response = client.post("/bot/webhook", json=_update(f"/start {code}"))
    assert response.status_code == 403
    assert app.state.logins.state(code) == "pending"
    assert sent == []


def test_a_request_with_a_wrong_secret_is_refused(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    code = app.state.logins.create("10.0.0.1")
    response = client.post(
        "/bot/webhook", json=_update(f"/start {code}"),
        headers={"X-Telegram-Bot-Api-Secret-Token": "0" * 64})
    assert response.status_code == 403
    assert app.state.logins.state(code) == "pending"
    assert sent == []


def test_a_start_from_a_private_chat_confirms_the_code(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    code = app.state.logins.create("10.0.0.1")
    assert _post(client, app, _update(f"/start {code}")).status_code == 200
    assert app.state.logins.state(code) == "confirmed"
    assert sent[0]["chat_id"] == 555
    assert code in sent[0]["text"]


def test_a_start_in_a_group_is_ignored(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    code = app.state.logins.create("10.0.0.1")
    update = _update(f"/start@{app.state.settings.bot_name} {code}",
                     chat_type="group")
    assert _post(client, app, update).status_code == 200
    assert app.state.logins.state(code) == "pending"
    assert sent == []


def test_a_start_without_a_code_only_gets_a_hint(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    assert _post(client, app, _update("/start")).status_code == 200
    assert len(sent) == 1
    assert "Войти через Telegram" in sent[0]["text"]


def test_an_unknown_code_gets_the_expired_answer(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    assert _post(client, app, _update("/start ZZZZZZZZ")).status_code == 200
    assert "истёк" in sent[0]["text"]


def test_an_update_without_a_message_is_ignored(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    assert _post(client, app, {"update_id": 1}).status_code == 200
    assert sent == []


def test_a_repeated_start_says_the_code_is_already_confirmed(tmp_path,
                                                            monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    code = app.state.logins.create("10.0.0.1")
    _post(client, app, _update(f"/start {code}"))
    _post(client, app, _update(f"/start {code}"))
    assert "уже подтверждён" in sent[1]["text"]
    assert app.state.logins.state(code) == "confirmed"


def test_a_failed_answer_does_not_cancel_the_confirmation(tmp_path,
                                                          monkeypatch):
    app, conn = _app(tmp_path)

    def boom(token, chat_id, text):
        raise telegram.TelegramError("sendMessage: HTTP 403")

    monkeypatch.setattr(telegram, "send_message", boom)
    client = TestClient(app)
    code = app.state.logins.create("10.0.0.1")
    assert _post(client, app, _update(f"/start {code}")).status_code == 200
    assert app.state.logins.state(code) == "confirmed"


def test_the_webhook_is_registered_when_the_panel_is_public(tmp_path,
                                                            monkeypatch):
    calls = []
    monkeypatch.setattr(telegram, "set_webhook",
                        lambda token, url, secret: calls.append((url, secret)))
    app, conn = _app(tmp_path, base_url="https://panel.example")
    with TestClient(app):
        pass
    assert calls == [("https://panel.example/bot/webhook",
                      telegram.webhook_secret(app.state.settings.secret_key))]


def test_the_webhook_is_not_registered_over_http(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(telegram, "set_webhook",
                        lambda token, url, secret: calls.append(url))
    app, conn = _app(tmp_path)
    with TestClient(app):
        pass
    assert calls == []


def test_a_failed_registration_does_not_stop_the_panel(tmp_path, monkeypatch):
    def boom(token, url, secret):
        raise telegram.TelegramError("setWebhook: HTTP 401")

    monkeypatch.setattr(telegram, "set_webhook", boom)
    app, conn = _app(tmp_path, base_url="https://panel.example")
    with TestClient(app) as client:
        assert client.get("/login").status_code == 200


def test_a_non_ascii_secret_is_refused(tmp_path, monkeypatch):
    client, app, sent = _client(tmp_path, monkeypatch)
    code = app.state.logins.create("10.0.0.1")
    # Сырые байты: клиент не отправляет не-ASCII строку в заголовке.
    response = client.post(
        "/bot/webhook", json=_update(f"/start {code}"),
        headers=[(b"x-telegram-bot-api-secret-token", b"caf\xe9")])
    assert response.status_code == 403
    assert app.state.logins.state(code) == "pending"
    assert sent == []
```

В `tests/conftest.py` добавить параметр `base_url` в оба помощника (остальное не трогать):

```python
def _settings(tmp_path, base_url="http://testserver") -> Settings:
    return Settings(
        bot_token="test-token",
        bootstrap_telegram_id="1",
        secret_key="test-secret",
        db_path=str(tmp_path / "fleet.db"),
        base_url=base_url,
        session_max_age_sec=1800,
        bot_name="fleet_test_bot",
    )


def _app(tmp_path, base_url="http://testserver"):
    """An app on an empty database, plus the connection to look into."""
    from app.db import connect, migrate
    from app.hub import Hub
    from app.main import create_app

    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path, base_url), db=conn, hub=Hub())
    return app, conn
```

- [ ] **Step 2: Запустить тесты и убедиться, что они падают**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests/test_bot_api.py -q
```

Ожидание: падения двух видов — `assert 404 == 403` (маршрута ещё нет) и `AttributeError: 'State' object has no attribute 'logins'`.

- [ ] **Step 3: Реализовать вебхук и подключить его**

Создать `app/bot_api.py`:

```python
"""Вебхук Telegram: обновления, которые подтверждают вход.

Единственный источник подтверждений.  Доверие держится на секрете в заголовке:
Telegram присылает его при каждой доставке, а чужой запрос тело не разбирает.
Вебхук базу не трогает: он только отмечает код в памяти и отвечает в чат.
"""

import asyncio
import hmac
import logging

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import Response

from . import telegram

router = APIRouter()
log = logging.getLogger(__name__)

SECRET_HEADER = "X-Telegram-Bot-Api-Secret-Token"

_HINT = ("Чтобы войти в панель, откройте страницу входа и нажмите "
         "«Войти через Telegram».")
_EXPIRED = "Код не найден или истёк. Откройте страницу входа и начните заново."
_ALREADY = "Вход с этим кодом уже подтверждён."
_CONFIRMED = ("Вход в панель подтверждён, код {code}. Вернитесь на страницу "
              "входа — она откроется сама.")


def _start_code(text: str) -> str | None:
    """Код из команды `/start <код>`.

    `None` — это не команда `/start` вовсе; пустая строка — `/start` без
    параметра; иначе сам код.
    """
    parts = text.split()
    if not parts:
        return None
    head = parts[0]
    if head != "/start" and not head.startswith("/start@"):
        return None
    return parts[1] if len(parts) > 1 else ""


async def _reply(settings, chat_id, text: str) -> None:
    """Ответить в чат; сбой ответа подтверждение не отменяет."""
    try:
        await asyncio.to_thread(telegram.send_message, settings.bot_token,
                                chat_id, text)
    except telegram.TelegramError as exc:
        log.warning("telegram reply failed: %s", exc)


@router.post("/bot/webhook")
async def webhook(request: Request):
    """Принять обновление Telegram и подтвердить вход, если это `/start <код>`."""
    settings = request.app.state.settings
    given = request.headers.get(SECRET_HEADER, "")
    expected = telegram.webhook_secret(settings.secret_key)
    # Байты: `compare_digest` на не-ASCII строках бросает `TypeError`, и такой
    # запрос получил бы 500 вместо 403.
    if not hmac.compare_digest(given.encode("utf-8"), expected.encode("utf-8")):
        # Тело не разбираем: чужой запрос не должен влиять ни на что.
        raise HTTPException(status_code=403, detail="forbidden")
    try:
        update = await request.json()
    except ValueError:
        log.warning("telegram webhook: the body is not JSON")
        return Response(status_code=200)
    message = update.get("message") if isinstance(update, dict) else None
    if not isinstance(message, dict):
        return Response(status_code=200)
    chat = message.get("chat") or {}
    sender = message.get("from") or {}
    text = message.get("text")
    # Только приватный чат: в группе чужой код подтвердил бы её участник.
    if (chat.get("type") != "private" or not sender.get("id")
            or not isinstance(text, str)):
        return Response(status_code=200)
    code = _start_code(text)
    if code is None:
        return Response(status_code=200)
    chat_id = chat.get("id")
    if not code:
        await _reply(settings, chat_id, _HINT)
        return Response(status_code=200)
    outcome = request.app.state.logins.confirm(
        code, str(sender["id"]), str(sender.get("username") or ""),
        str(sender.get("first_name") or ""))
    if outcome == "confirmed":
        answer = _CONFIRMED.format(code=code)
    elif outcome == "already":
        answer = _ALREADY
    else:
        answer = _EXPIRED
    await _reply(settings, chat_id, answer)
    return Response(status_code=200)
```

Заменить `app/main.py` целиком:

```python
import asyncio
import logging
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates

from . import telegram
from .config import Settings, load_settings
from .db import ThreadLocalConnection, database_path, migrate
from .hub import Hub
from .limiter import Limiter
from .logins import PendingLogins

BASE_DIR = Path(__file__).parent
templates = Jinja2Templates(directory=str(BASE_DIR / "templates"))
log = logging.getLogger(__name__)

# Куда Telegram присылает обновления; адрес собирается из FLEET_BASE_URL.
WEBHOOK_PATH = "/bot/webhook"


@asynccontextmanager
async def _lifespan(app: FastAPI):
    """При старте сказать Telegram, куда слать обновления.

    Без вебхука панель работает, но вход через приложение не подтверждается:
    сообщение бота уходит в никуда.  Адрес без https вебхуком быть не может,
    поэтому локальный запуск просто предупреждает.
    """
    settings = app.state.settings
    if settings.base_url.startswith("https://"):
        try:
            await asyncio.to_thread(
                telegram.set_webhook, settings.bot_token,
                settings.base_url + WEBHOOK_PATH,
                telegram.webhook_secret(settings.secret_key))
        except telegram.TelegramError as exc:
            log.warning("setWebhook failed: %s", exc)
    else:
        log.warning("FLEET_BASE_URL is not https: the Telegram webhook is not set")
    yield


def create_app(settings: Settings | None = None, db=None, hub: Hub | None = None) -> FastAPI:
    settings = settings if settings is not None else load_settings()
    app = FastAPI(lifespan=_lifespan)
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
    # The pairing code is six digits for ten minutes, so the attempts on it
    # are limited.  The counter lives in the application: every `create_app`
    # gets its own, and a restart of the process clears the window.  Inside
    # it the counter is per caller address, so one phone that mistypes the
    # code cannot lock pairing for the others.
    app.state.limiter = Limiter()
    # Коды входа живут в памяти процесса: их сотни, они одноразовые и на пять
    # минут, а перезапуск посреди входа безопасен.
    app.state.logins = PendingLogins()
    app.state.templates = templates
    app.mount("/static", StaticFiles(directory=str(BASE_DIR / "static")), name="static")
    from . import auth
    app.include_router(auth.router)
    from . import agent_api
    app.include_router(agent_api.router)
    from . import panel_api
    app.include_router(panel_api.router)
    from . import admin_api
    app.include_router(admin_api.router)
    from . import bot_api
    app.include_router(bot_api.router)
    return app
```

- [ ] **Step 4: Запустить тесты и убедиться, что они проходят**

```bash
.venv/bin/python -m pytest tests/test_bot_api.py -q
```

Ожидание: `13 passed`.

- [ ] **Step 5: Прогнать весь набор**

```bash
.venv/bin/python -m pytest tests -q
```

Ожидание: `156 passed`.

- [ ] **Step 6: Закоммитить**

```bash
git add app/bot_api.py app/main.py tests/test_bot_api.py tests/conftest.py
git -c user.name="GenaLC" -c user.email="genadiyromanov02@gmail.com" \
    commit -m "feat: вебхук Telegram и его регистрация при старте"
```

---

### Task 4: Маршруты входа, страница с QR, удаление виджета

**Files:**
- Modify: `app/auth.py`
- Modify: `app/templates/login.html` (полная замена)
- Modify: `app/static/app.css`
- Modify: `pyproject.toml`
- Modify: `tests/conftest.py`
- Modify: `tests/test_auth.py`
- Test: `tests/test_login_flow.py`

**Interfaces:**
- Consumes: `app.logins.PendingLogins` и `TooManyLogins` (Task 1), `auth.find_or_create_user`, `auth.session_cookie`, `auth.current_user`.
- Produces: `POST /auth/telegram/start`, `GET /auth/telegram/status`, страница `/login`; публичная функция `auth.read_login_code(secret_key: str, raw: str | None) -> str | None`; константа `LOGIN_TTL_SEC = 300`.

- [ ] **Step 1: Написать падающие тесты**

Создать `tests/test_login_flow.py`:

```python
from fastapi.testclient import TestClient

from app import auth, telegram
from conftest import _agent, _app, _session_for


def _client(tmp_path, bot_name="fleet_test_bot"):
    app, conn = _app(tmp_path, bot_name=bot_name)
    return TestClient(app), app


def _code_of(client, app):
    """Код входа, который панель положила в cookie браузера."""
    return auth.read_login_code(app.state.settings.secret_key,
                                client.cookies.get("fleet-login"))


def _confirm(client, app, code, telegram_id=1, username="boss",
             first_name="Boss"):
    return client.post(
        "/bot/webhook",
        json={"update_id": 1,
              "message": {"message_id": 1,
                          "chat": {"id": 555, "type": "private"},
                          "from": {"id": telegram_id, "username": username,
                                   "first_name": first_name},
                          "text": f"/start {code}"}},
        headers={"X-Telegram-Bot-Api-Secret-Token":
                 telegram.webhook_secret(app.state.settings.secret_key)})


def test_the_start_creates_a_code_and_puts_it_into_a_signed_cookie(tmp_path):
    client, app = _client(tmp_path)
    response = client.post("/auth/telegram/start", follow_redirects=False)
    assert response.status_code == 303
    assert response.headers["location"] == "/login"
    raw = client.cookies.get("fleet-login")
    assert raw is not None
    code = _code_of(client, app)
    assert code and len(code) == 8
    # Код не лежит в cookie в открытом виде.
    assert code not in raw
    assert app.state.logins.state(code) == "pending"


def test_the_page_offers_a_button_and_no_widget(tmp_path):
    client, app = _client(tmp_path)
    response = client.get("/login")
    assert "Войти через Telegram" in response.text
    assert "telegram-widget.js" not in response.text
    assert "data-telegram-login" not in response.text
    assert response.headers["cache-control"] == "no-store"


def test_the_page_shows_the_code_the_link_and_a_qr(tmp_path):
    client, app = _client(tmp_path)
    client.post("/auth/telegram/start", follow_redirects=False)
    code = _code_of(client, app)
    body = client.get("/login").text
    assert code in body
    assert f"https://t.me/fleet_test_bot?start={code}" in body
    assert "<svg" in body


def test_the_code_never_travels_in_a_url(tmp_path):
    client, app = _client(tmp_path)
    start = client.post("/auth/telegram/start", follow_redirects=False)
    code = _code_of(client, app)
    status = client.get("/auth/telegram/status")
    assert start.headers["location"] == "/login"
    assert code not in str(status.request.url)
    assert str(status.request.url).endswith("/auth/telegram/status")
    assert status.json() == {"state": "pending"}


def test_a_confirmed_code_signs_the_browser_in(tmp_path, monkeypatch):
    monkeypatch.setattr(telegram, "send_message", lambda *args, **kwargs: None)
    client, app = _client(tmp_path)
    client.post("/auth/telegram/start", follow_redirects=False)
    code = _code_of(client, app)
    assert _confirm(client, app, code).status_code == 200
    response = client.get("/auth/telegram/status")
    assert response.json() == {"state": "ok"}
    assert client.cookies.get("fleet-session") is not None
    # Код одноразовый: в хранилище его больше нет, cookie входа удалена.
    assert app.state.logins.state(code) == "unknown"
    assert client.cookies.get("fleet-login") is None
    assert client.get("/auth/telegram/status").json() == {"state": "none"}


def test_an_unlinked_telegram_gets_no_session(tmp_path, monkeypatch):
    monkeypatch.setattr(telegram, "send_message", lambda *args, **kwargs: None)
    client, app = _client(tmp_path)
    client.post("/auth/telegram/start", follow_redirects=False)
    code = _code_of(client, app)
    _confirm(client, app, code, telegram_id=778, username="guest",
             first_name="Guest")
    response = client.get("/auth/telegram/status")
    assert response.json() == {"state": "unlinked"}
    assert client.cookies.get("fleet-session") is None
    assert client.cookies.get("fleet-login") is None


def test_without_a_cookie_there_is_nothing_to_wait_for(tmp_path):
    client, app = _client(tmp_path)
    assert client.get("/auth/telegram/status").json() == {"state": "none"}


def test_a_signed_in_user_is_sent_inside(tmp_path):
    app, conn = _app(tmp_path)
    _agent(conn, 1)
    client = TestClient(app)
    client.cookies.set("fleet-session", _session_for(app, 1))
    response = client.get("/login", follow_redirects=False)
    assert response.status_code == 303
    assert response.headers["location"] == "/"


def test_without_a_bot_name_there_is_no_login(tmp_path):
    client, app = _client(tmp_path, bot_name="")
    body = client.get("/login").text
    assert "FLEET_BOT_NAME" in body
    assert "Войти через Telegram" not in body


def test_the_ninth_code_from_one_address_is_refused(tmp_path):
    app, conn = _app(tmp_path)
    # Каждый вызов — новый браузер без cookie: старый код не вытесняется.
    for _ in range(8):
        response = TestClient(app).post("/auth/telegram/start",
                                        follow_redirects=False)
        assert response.status_code == 303
    response = TestClient(app).post("/auth/telegram/start",
                                    follow_redirects=False)
    assert response.status_code == 429
```

В `tests/conftest.py` добавить параметр `bot_name` (остальное не трогать):

```python
def _settings(tmp_path, base_url="http://testserver",
              bot_name="fleet_test_bot") -> Settings:
    return Settings(
        bot_token="test-token",
        bootstrap_telegram_id="1",
        secret_key="test-secret",
        db_path=str(tmp_path / "fleet.db"),
        base_url=base_url,
        session_max_age_sec=1800,
        bot_name=bot_name,
    )


def _app(tmp_path, base_url="http://testserver", bot_name="fleet_test_bot"):
    """An app on an empty database, plus the connection to look into."""
    from app.db import connect, migrate
    from app.hub import Hub
    from app.main import create_app

    conn = connect(tmp_path / "fleet.db")
    migrate(conn)
    app = create_app(settings=_settings(tmp_path, base_url, bot_name), db=conn,
                     hub=Hub())
    return app, conn
```

- [ ] **Step 2: Запустить тесты и убедиться, что они падают**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests/test_login_flow.py -q
```

Ожидание: ошибка сбора — `ImportError: cannot import name 'read_login_code' from 'app.auth'`.

- [ ] **Step 3: Добавить зависимость и поставить её**

В `pyproject.toml` в список `dependencies` добавить строку `"segno==1.6.6",` (остальные не трогать):

```toml
dependencies = [
    "fastapi==0.168.1",
    "uvicorn==0.58.0",
    "jinja2==3.1.6",
    "itsdangerous==2.2.0",
    "python-multipart==0.0.34",
    "segno==1.6.6",
]
```

```bash
.venv/bin/pip install -q segno==1.6.6
```

- [ ] **Step 4: Переписать `app/auth.py`**

Удалить из файла: константы `AUTH_DATE_MAX_AGE_SEC` и `AUTH_DATE_FUTURE_TOLERANCE_SEC`, функции `verify_telegram_hash` и `auth_date_is_fresh`, маршрут `POST /auth/telegram` вместе с его телом. Импорты `hashlib` и `hmac` после этого не нужны — убрать. `find_or_create_user`, `link_identity`, `serializer`, `session_cookie`, `current_user`, `test_connection` и `GET /login` (его тело заменяется ниже) остаются.

Импорты в начале файла заменить на:

```python
import asyncio
import logging
import time

import segno
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import JSONResponse, RedirectResponse
from itsdangerous import URLSafeTimedSerializer

from .config import Settings
from .db import connect, migrate
from .logins import TooManyLogins

router = APIRouter()
log = logging.getLogger(__name__)

# Сколько живёт код входа и cookie, которая его несёт.
LOGIN_TTL_SEC = 300

# Цвета QR: тёмные модули на светлой подложке — страница тёмная, а камера
# телефона инвертированный код не прочитает.
QR_DARK = "#111418"
QR_LIGHT = "#ffffff"
```

После `current_user` добавить:

```python
def _login_serializer(secret_key: str) -> URLSafeTimedSerializer:
    return URLSafeTimedSerializer(secret_key, salt="fleet-login")


def read_login_code(secret_key: str, raw: str | None) -> str | None:
    """Код входа из значения cookie; None — если его нет или он не читается."""
    if not raw:
        return None
    try:
        data = _login_serializer(secret_key).loads(raw, max_age=LOGIN_TTL_SEC)
    except Exception:
        return None
    code = data.get("code") if isinstance(data, dict) else None
    return code if isinstance(code, str) and code else None


def _login_code(request: Request) -> str | None:
    return read_login_code(request.app.state.settings.secret_key,
                           request.cookies.get("fleet-login"))


def login_cookie(response, code: str, settings: Settings) -> None:
    """Положить код входа в cookie браузера."""
    token = _login_serializer(settings.secret_key).dumps({"code": code})
    response.set_cookie(
        "fleet-login", token,
        max_age=LOGIN_TTL_SEC,
        httponly=True,
        samesite="lax",
        secure=settings.base_url.startswith("https"),
    )


def _drop_login_cookie(response, settings: Settings) -> None:
    response.delete_cookie(
        "fleet-login", path="/",
        httponly=True,
        samesite="lax",
        secure=settings.base_url.startswith("https"),
    )


def _no_store(response):
    """Страница и ответы входа несут код: кэшировать их нельзя."""
    response.headers["Cache-Control"] = "no-store"
    return response


def _status(state: str) -> JSONResponse:
    return _no_store(JSONResponse({"state": state}))
```

Маршруты входа заменить на:

```python
@router.get("/login")
def login_page(request: Request):
    """Страница входа: кнопка или ожидание подтверждения из приложения."""
    settings = request.app.state.settings
    if current_user(request) is not None:
        return RedirectResponse("/", status_code=303)
    code = _login_code(request) if settings.bot_name else None
    url = f"https://t.me/{settings.bot_name}?start={code}" if code else None
    qr = segno.make(url).svg_inline(
        scale=6, border=2, dark=QR_DARK, light=QR_LIGHT) if url else None
    response = request.app.state.templates.TemplateResponse(
        request=request, name="login.html",
        context={"bot_name": settings.bot_name, "code": code, "url": url,
                 "qr": qr})
    return _no_store(response)


@router.post("/auth/telegram/start")
async def auth_telegram_start(request: Request):
    """Начать вход: выдать код и ссылку на бота."""
    settings = request.app.state.settings
    logins = request.app.state.logins
    old = _login_code(request)
    if old:
        # Браузер начал новый вход: старый код больше не нужен.
        logins.discard(old)
    address = request.client.host if request.client is not None else ""
    try:
        code = logins.create(address)
    except TooManyLogins:
        raise HTTPException(status_code=429, detail="too many logins")
    response = RedirectResponse("/login", status_code=303)
    login_cookie(response, code, settings)
    return response


@router.get("/auth/telegram/status")
async def auth_telegram_status(request: Request):
    """Состояние входа браузера, который его начал."""
    settings = request.app.state.settings
    logins = request.app.state.logins
    code = _login_code(request)
    if code is None:
        return _status("none")
    state = logins.state(code)
    if state == "pending":
        return _status("pending")
    if state == "unknown":
        return _status("expired")
    claimed = logins.claim(code)
    if claimed is None:
        # Пока шёл опрос, код забрал другой запрос этого же браузера.
        return _status("expired")
    user_id, _ = await asyncio.to_thread(
        find_or_create_user, request.app.state.db,
        claimed["telegram_id"], claimed["username"], claimed["first_name"],
        bootstrap_id=settings.bootstrap_telegram_id)
    if user_id is None:
        # Telegram ещё не привязан к агенту: сессии нет, запись ждёт админа.
        response = _status("unlinked")
        _drop_login_cookie(response, settings)
        return response
    response = _status("ok")
    session_cookie(response, user_id, settings)
    _drop_login_cookie(response, settings)
    return response
```

- [ ] **Step 5: Заменить страницу входа**

Заменить `app/templates/login.html` целиком:

```html
<!doctype html>
<html lang="ru">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Панель парка — вход</title>
  <link rel="stylesheet" href="{{ url_for('static', path='/app.css') }}">
</head>
<body>
  <h1>Панель парка шлюзов</h1>
  {% if not bot_name %}
  <p class="note note--bad">Не задано имя бота: заполните <code>FLEET_BOT_NAME</code>
     в <code>.env</code> и перезапустите панель.</p>
  {% elif code %}
  <p>Откройте Telegram и нажмите <b>Start</b> в чате с ботом.</p>
  <p class="login-code">{{ code }}</p>
  <p><a class="button" href="{{ url }}">Открыть Telegram</a></p>
  <div class="login-qr">{{ qr | safe }}</div>
  <p class="note">Код действует 5 минут. Страница откроется сама, как только вход
     подтверждён.</p>
  <p class="note note--bad is-hidden" id="login-status" role="alert"></p>
  <div class="is-hidden" id="login-restart">
    <form method="post" action="/auth/telegram/start">
      <button class="button" type="submit">Начать заново</button>
    </form>
  </div>
  <script>
    // Подтверждение приходит из приложения Telegram, а не из браузера: страница
    // только опрашивает панель и уходит внутрь, когда код подтверждён.
    (function () {
      var status = document.getElementById('login-status');
      var restart = document.getElementById('login-restart');
      var timer = setInterval(function () {
        fetch('/auth/telegram/status', {headers: {'Accept': 'application/json'}})
          .then(function (response) { return response.json(); })
          .then(function (data) {
            if (data.state === 'pending') { return; }
            clearInterval(timer);
            if (data.state === 'ok') { location.href = '/'; return; }
            status.textContent = data.state === 'unlinked'
              ? 'Этот Telegram ещё не привязан ни к одному агенту. Попросите администратора привязать его в разделе «Админка».'
              : 'Код истёк.';
            status.classList.remove('is-hidden');
            restart.classList.remove('is-hidden');
          })
          .catch(function () {
            // Сеть мигнула: скажет следующий опрос.
          });
      }, 2000);
    })();
  </script>
  {% else %}
  <p>Вход подтверждается в приложении Telegram: панель покажет код и ссылку на бота.</p>
  <form method="post" action="/auth/telegram/start">
    <button class="button" type="submit">Войти через Telegram</button>
  </form>
  {% endif %}
</body>
</html>
```

В конец `app/static/app.css` добавить:

```css
/* Страница входа: код и QR на светлой подложке. */
.login-code {
  margin: 0 0 12px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 28px;
  letter-spacing: .14em;
  user-select: all;
}

.login-qr {
  display: inline-block;
  margin-bottom: 12px;
  padding: 12px;
  background: #fff;
  border-radius: 8px;
  line-height: 0;
}
```

- [ ] **Step 6: Убрать тесты виджета**

Заменить `tests/test_auth.py` целиком — из 17 тестов остаются 5, проверяющих `find_or_create_user` и `link_identity`:

```python
from app import auth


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
```

- [ ] **Step 7: Запустить тесты и убедиться, что они проходят**

```bash
.venv/bin/python -m pytest tests/test_login_flow.py tests/test_auth.py -q
```

Ожидание: `15 passed` (10 новых тестов входа и 5 оставшихся в `test_auth.py`).

- [ ] **Step 8: Прогнать весь набор**

```bash
.venv/bin/python -m pytest tests -q
```

Ожидание: `154 passed` (156 после Task 3, минус 12 тестов виджета, плюс 10 новых).

- [ ] **Step 9: Закоммитить**

```bash
git add app/auth.py app/templates/login.html app/static/app.css pyproject.toml \
        tests/test_auth.py tests/test_login_flow.py tests/conftest.py
git -c user.name="GenaLC" -c user.email="genadiyromanov02@gmail.com" \
    commit -m "feat: вход через приложение Telegram вместо веб-виджета"
```

---

### Task 5: Документация и выкатка

**Files:**
- Modify: `README.md`
- Modify (на VPS): `/opt/fleet` — перенос кода, пересборка образа, перезапуск `app`

**Interfaces:**
- Consumes: всё, что построено в Task 1–4.
- Produces: обновлённый README; работающий вход на `https://lumaphone.app`.

- [ ] **Step 1: Привести README в соответствие**

В разделе «Что умеет панель на этапе 1» добавить первым пунктом:

```markdown
- Вход — через приложение Telegram: панель показывает код, ссылку и QR-код,
  подтверждение — кнопка Start в чате с ботом. Веб-виджет входа удалён:
  он требовал сессии Telegram в том же браузере.
```

Пункты 2 и 3 раздела «На VPS» заменить на:

```markdown
2. `deploy/.env` (рядом с `docker-compose.yml`): `FLEET_BOT_TOKEN`,
   `FLEET_SECRET_KEY`, `FLEET_BOOTSTRAP_TELEGRAM_ID`,
   `FLEET_BOT_NAME=<имя бота без @>`,
   `FLEET_BASE_URL=https://<домен>`.
   Без `FLEET_BOT_NAME` вход невозможен: страница `/login` покажет сообщение
   вместо кнопки, потому что глубокая ссылка на бота строится из имени.
   `FLEET_BASE_URL` обязан быть https: при старте панель ставит на этот адрес
   вебхук Telegram (`setWebhook`), и по http Telegram его не примет.
   Пустое `FLEET_BOOTSTRAP_TELEGRAM_ID` делает администратором первого
   вошедшего: пока в базе нет ни одного администратора, роль `admin`
   получает тот, кто вошёл первым. Задайте переменную — иначе
   администратором станет тот, кто откроет панель раньше вас. Пока
   переменная пустая, панель показывает на дашборде баннер с этим
   предупреждением.
3. DNS: A-запись домена на IP сервера. Caddy сам берёт сертификат.
   В @BotFather ничего настраивать не нужно: вход идёт через глубокую ссылку
   `https://t.me/<бот>?start=<код>` и кнопку Start в приложении, домен к боту
   не привязывается. Имя в `FLEET_BOT_NAME` обязано совпадать с `username`
   бота, чей токен лежит в `FLEET_BOT_TOKEN`.
```

- [ ] **Step 2: Прогнать набор и закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests -q
```

Ожидание: `154 passed`.

```bash
git add README.md
git -c user.name="GenaLC" -c user.email="genadiyromanov02@gmail.com" \
    commit -m "docs: вход через приложение Telegram"
```

- [ ] **Step 3: Перенести код на VPS и пересобрать образ**

```bash
KEY="$HOME/.ssh/fleet_vps_ed25519"
git -C ~/Desktop/Minimax/fleet-console archive HEAD \
  | ssh -i "$KEY" -o ConnectTimeout=20 root@192.142.54.14 'tar -x -C /opt/fleet'
ssh -i "$KEY" -o ConnectTimeout=20 root@192.142.54.14 \
  'cd /opt/fleet && docker compose -f deploy/docker-compose.yml build app && docker compose -f deploy/docker-compose.yml up -d app'
```

`deploy/.env` на сервере не отслеживается, поэтому архив его не трогает.

- [ ] **Step 4: Проверить, что вебхук встал и панель отвечает**

```bash
ssh -i "$KEY" -o ConnectTimeout=20 root@192.142.54.14 'bash -s' <<'SH'
TOKEN="$(grep "^FLEET_BOT_TOKEN=" /opt/fleet/deploy/.env | cut -d= -f2-)"
curl -s "https://api.telegram.org/bot${TOKEN}/getWebhookInfo" \
  | python3 -c "import json,sys; d=json.load(sys.stdin)['result']; print('url:', d.get('url')); print('pending:', d.get('pending_update_count')); print('last_error:', d.get('last_error_message', 'нет'))"
docker compose -f /opt/fleet/deploy/docker-compose.yml logs app --tail 20
SH
curl -s -o /dev/null -w 'страница входа: %{http_code}\n' https://lumaphone.app/login
```

Ожидание: `url: https://lumaphone.app/bot/webhook`, `last_error: нет`,
`страница входа: 200`. Токен в вывод не попадает.

- [ ] **Step 5: Отчитаться**

Сообщить заказчику: панель обновлена, вебхук зарегистрирован, вход через
приложение готов. **Сам вход не выполнять** — вход в Telegram выполняет
заказчик: он открывает `https://lumaphone.app/login`, нажимает «Войти через
Telegram», открывает бота по ссылке или QR-коду и жмёт Start. Первый вошедший
станет администратором; закрепление `FLEET_BOOTSTRAP_TELEGRAM_ID` на его
Telegram id — отдельное решение заказчика.

---

### Task 6: Правки по итогам финального ревью

**Files:**
- Modify: `app/bot_api.py`
- Modify: `app/main.py`
- Modify: `app/auth.py`
- Modify: `app/templates/login.html`
- Modify: `README.md`
- Modify: `deploy/docker-compose.yml`
- Modify: `deploy/Caddyfile`
- Modify: `tests/test_bot_api.py`
- Modify: `tests/test_login_flow.py`

**Interfaces:**
- Consumes: всё, что построено в Task 1–5.
- Produces: повторную регистрацию вебхука при попытке входа, сообщение об ошибке на странице входа, предупреждение о нескольких воркерах при старте, тест на истёкший код, README и комментарии `deploy/` без упоминания виджета.

- [ ] **Step 1: Написать тесты**

В `tests/test_login_flow.py` добавить импорт

```python
from app.logins import PendingLogins
```

и тест

```python
def test_an_expired_code_is_reported_as_expired(tmp_path):
    client, app = _client(tmp_path)
    # Срок жизни нулевой: код уходит из памяти сразу после создания.
    app.state.logins = PendingLogins(ttl_sec=0.0)
    client.post("/auth/telegram/start", follow_redirects=False)
    response = client.get("/auth/telegram/status")
    assert response.json() == {"state": "expired"}
    assert client.cookies.get("fleet-session") is None
```

В `tests/test_bot_api.py` добавить `import logging` и пять тестов:

```python
def test_a_login_retries_the_webhook_after_a_failed_start(tmp_path, monkeypatch):
    calls = []

    def flaky(token, url, secret):
        calls.append(url)
        if len(calls) == 1:
            raise telegram.TelegramError("setWebhook: HTTP 401")

    monkeypatch.setattr(telegram, "set_webhook", flaky)
    app, conn = _app(tmp_path, base_url="https://panel.example")
    with TestClient(app) as client:
        assert client.get("/login").status_code == 200
        response = client.post("/auth/telegram/start", follow_redirects=False)
        assert response.status_code == 303
        assert response.headers["location"] == "/login"
        assert client.cookies.get("fleet-login") is not None
    assert len(calls) == 2


def test_a_login_is_refused_while_the_webhook_cannot_be_registered(tmp_path,
                                                                   monkeypatch):
    def boom(token, url, secret):
        raise telegram.TelegramError("setWebhook: HTTP 401")

    monkeypatch.setattr(telegram, "set_webhook", boom)
    app, conn = _app(tmp_path, base_url="https://panel.example")
    with TestClient(app) as client:
        response = client.post("/auth/telegram/start", follow_redirects=False)
        assert response.status_code == 303
        assert response.headers["location"] == "/login?error=bot"
        assert client.cookies.get("fleet-login") is None
        body = client.get("/login").text
        assert "Не удалось связаться с ботом Telegram" in body
        assert "Войти через Telegram" in body


def test_a_registered_webhook_is_not_registered_again(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(telegram, "set_webhook",
                        lambda token, url, secret: calls.append(url))
    app, conn = _app(tmp_path, base_url="https://panel.example")
    with TestClient(app) as client:
        client.post("/auth/telegram/start", follow_redirects=False)
        client.post("/auth/telegram/start", follow_redirects=False)
    assert len(calls) == 1


def test_the_start_does_not_touch_telegram_over_http(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(telegram, "set_webhook",
                        lambda token, url, secret: calls.append(url))
    app, conn = _app(tmp_path)
    with TestClient(app) as client:
        response = client.post("/auth/telegram/start", follow_redirects=False)
    assert response.status_code == 303
    assert calls == []


def test_several_workers_are_reported_at_startup(tmp_path, monkeypatch, caplog):
    monkeypatch.setenv("WEB_CONCURRENCY", "2")
    app, conn = _app(tmp_path)
    with caplog.at_level(logging.WARNING):
        with TestClient(app):
            pass
    assert "WEB_CONCURRENCY" in caplog.text
```

- [ ] **Step 2: Запустить тесты и убедиться, что они падают**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests/test_login_flow.py tests/test_bot_api.py -q
```

Ожидание: падают ровно три теста — `test_a_login_retries_the_webhook_after_a_failed_start`
(вебхук вызван один раз, а не два), `test_a_login_is_refused_while_the_webhook_cannot_be_registered`
(переход на `/login`, а не на `/login?error=bot`) и
`test_several_workers_are_reported_at_startup` (в журнале нет слова `WEB_CONCURRENCY`).
Остальные три теста проходят и до правки: они стерегут поведение, которое не должно
появиться или пропасть.

- [ ] **Step 3: Реализовать повторную регистрацию вебхука**

В `app/bot_api.py` добавить константу и функцию, а декоратор маршрута перевести на константу:

```python
WEBHOOK_PATH = "/bot/webhook"


async def register_webhook(app) -> bool:
    """Поставить вебхук Telegram.

    False — адрес панели не https или Telegram недоступен; что делать дальше,
    решает вызывающий.  Секрет вебхука выводится из ключа сессий.
    """
    settings = app.state.settings
    if not settings.base_url.startswith("https://"):
        return False
    try:
        await asyncio.to_thread(
            telegram.set_webhook, settings.bot_token,
            settings.base_url + WEBHOOK_PATH,
            telegram.webhook_secret(settings.secret_key))
    except telegram.TelegramError as exc:
        log.warning("setWebhook failed: %s", exc)
        return False
    return True
```

Декоратор маршрута становится `@router.post(WEBHOOK_PATH)`; путь не меняется.

В `app/main.py`:

- убрать локальную константу `WEBHOOK_PATH` и импортировать её вместе с функцией:
  `from .bot_api import WEBHOOK_PATH, register_webhook`; добавить `import os`;
- в `create_app` выставить `app.state.webhook_ready = False` — lifespan при
  `TestClient` без контекстного менеджера не запускается, а атрибут нужен маршруту;
- lifespan привести к виду:

```python
@asynccontextmanager
async def _lifespan(app: FastAPI):
    settings = app.state.settings
    if settings.base_url.startswith("https://"):
        app.state.webhook_ready = await register_webhook(app)
    else:
        log.warning("FLEET_BASE_URL is not https: the Telegram webhook is not set")
    workers = _configured_workers()
    if workers > 1:
        log.warning(
            "WEB_CONCURRENCY=%s: login codes live in one process, "
            "run a single worker", workers)
    yield
```

- добавить рядом с `_lifespan`:

```python
def _configured_workers() -> int:
    """Сколько воркеров попросил uvicorn; 1, если значение не число."""
    try:
        return int(os.environ.get("WEB_CONCURRENCY", "1"))
    except ValueError:
        return 1
```

В `app/auth.py` добавить импорт `from .bot_api import register_webhook`, передать в
контекст страницы `"error": request.query_params.get("error")` и переписать маршрут:

```python
@router.post("/auth/telegram/start")
async def auth_telegram_start(request: Request):
    """Начать вход: выдать код и ссылку на бота."""
    settings = request.app.state.settings
    logins = request.app.state.logins
    old = _login_code(request)
    if (settings.base_url.startswith("https://")
            and not request.app.state.webhook_ready):
        if await register_webhook(request.app):
            request.app.state.webhook_ready = True
        else:
            # Без вебхука код не подтвердить: старый код тоже бесполезен.
            if old:
                logins.discard(old)
            response = RedirectResponse("/login?error=bot", status_code=303)
            _drop_login_cookie(response, settings)
            return response
    if old:
        # Браузер начал новый вход: старый код больше не нужен.
        logins.discard(old)
    address = request.client.host if request.client is not None else ""
    try:
        code = logins.create(address)
    except TooManyLogins:
        raise HTTPException(status_code=429, detail="too many logins")
    response = RedirectResponse("/login", status_code=303)
    login_cookie(response, code, settings)
    return response
```

- [ ] **Step 4: Показать ошибку на странице входа**

В `app/templates/login.html` в ветке `{% else %}` (кода нет) перед формой добавить:

```html
  {% if error == "bot" %}
  <p class="note note--bad">Не удалось связаться с ботом Telegram: панель не смогла
     зарегистрировать вебхук. Проверьте <code>FLEET_BOT_TOKEN</code> и
     <code>FLEET_BASE_URL</code> и попробуйте снова.</p>
  {% endif %}
```

- [ ] **Step 5: Привести README и комментарии deploy в соответствие**

В `README.md`, пункт 2 раздела «На VPS», сразу после фразы про `FLEET_BASE_URL`
добавить:

```markdown
   Если при старте вебхук поставить не удалось, панель повторит попытку при
   следующем нажатии «Войти через Telegram»; если и она не удалась, страница
   входа скажет об этом, а код не выдаст.
```

В конец пункта 6 того же раздела добавить:

```markdown
   Коды входа живут в памяти процесса, поэтому панель запускается одним
   воркером uvicorn: не добавляйте `--workers` и не задавайте `WEB_CONCURRENCY`
   больше 1. При нескольких воркерах вебхук и опрос браузера попадают в разные
   процессы, и вход не подтверждается; при `WEB_CONCURRENCY` больше 1 панель
   пишет об этом предупреждение в журнал при старте.
```

В `deploy/docker-compose.yml` комментарий у `FLEET_BOT_NAME` заменить на:

```yaml
      # Имя пользователя бота в Telegram (без @): из него строится глубокая
      # ссылка https://t.me/<бот>?start=<код>. Без имени страница /login
      # покажет сообщение вместо кнопки входа.
```

В `deploy/Caddyfile` комментарий про отсутствие CSP заменить на:

```
	# Content-Security-Policy здесь нет намеренно: страница входа несёт
	# инлайновый скрипт опроса и инлайновый SVG с QR-кодом, а строгий CSP
	# потребовал бы вынести скрипт в файл и описать его хешем. CSP вернётся
	# в этапе 2 вместе с этим переносом.
```

Поведение Caddy и Compose не меняется — только комментарии.

- [ ] **Step 6: Запустить тесты и убедиться, что они проходят**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests/test_login_flow.py tests/test_bot_api.py -q
```

Ожидание: все тесты обоих файлов проходят.

- [ ] **Step 7: Прогнать весь набор**

```bash
cd ~/Desktop/Minimax/fleet-console
.venv/bin/python -m pytest tests -q
```

Ожидание: `160 passed`.

- [ ] **Step 8: Закоммитить**

```bash
cd ~/Desktop/Minimax/fleet-console
git add app/bot_api.py app/main.py app/auth.py app/templates/login.html README.md \
    deploy/docker-compose.yml deploy/Caddyfile tests/test_bot_api.py tests/test_login_flow.py
git -c user.name="GenaLC" -c user.email="genadiyromanov02@gmail.com" \
    commit -m "fix: вебхук повторяется при входе, предупреждение о воркерах"
```
