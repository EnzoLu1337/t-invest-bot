# Invest Bot

Личный бот для T-Bank Инвестиций: вечерняя сводка по рынку с точными данными портфеля,
ответы на вопросы в Telegram, в дальнейшем — торговля в песочнице и на отдельном счёте.

Дизайн первого этапа: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.

## Что нужно

- Установленный JDK 25, указанный в `JAVA_HOME`
- Docker (через Colima: `colima start`, только для macOS)

## Токены и настройки

Все секреты лежат в `.env` (он не попадает в git). Шаблон — `.env.example`: `cp -n .env.example .env`.

1. **Токен T-Invest API — только чтение.** Приложение T-Bank Инвестиции или
   <https://www.tbank.ru/invest/settings/api/> → «Токены T-Invest API» → «Создать токен» → доступ
   «Только чтение», выбрать нужные счета. Токен показывается один раз — сразу вставьте его в `TINVEST_TOKEN`.
   Токен с полным доступом на этом этапе не нужен и не должен использоваться.
2. **Бот Telegram.** Напишите [@BotFather](https://t.me/BotFather) команду `/newbot`, задайте имя.
   Полученный токен — в `TELEGRAM_BOT_TOKEN`.
3. **Ваш chat id.** Напишите своему боту любое сообщение, затем (токен не попадёт в историю команд):

   ```bash
   read -rs TG && curl -s "https://api.telegram.org/bot$TG/getUpdates" | grep -o '\"chat\":{\"id\":[0-9-]*'
   ```

   Число после `"id":` — в `TELEGRAM_CHAT_ID`. Бот отвечает только этому чату, остальные игнорирует.

## Что умеет бот сейчас

- `/portfolio` — портфель по всем открытым счетам: стоимость, деньги, позиции с долями, проверка сходимости
  с итогом брокера. Заодно сохраняет снимок дня. Если T-Invest недоступен — показывает последний сохранённый снимок.
- `/help` — список команд.
- По будням в 19:05 МСК бот сам сохраняет снимок портфеля и синхронизирует операции.

## Сборка и тесты

```bash
# Только macOS с Colima
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
./gradlew build
```

## Запуск на сервере

```bash
cp -n .env.example .env  # заполнить пароли
./gradlew :app:bootJar
docker compose up -d --build
docker compose ps         # оба сервиса должны быть healthy
```

Данные PostgreSQL хранятся в Docker volume `pgdata`; резервное копирование — средствами сервера.
