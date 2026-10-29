# Invest Bot

Личный бот для T-Bank Инвестиций: вечерняя сводка по рынку с точными данными портфеля,
ответы на вопросы в Telegram, в дальнейшем — торговля в песочнице и на отдельном счёте.

Дизайн первого этапа: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.

## Что нужно

- JDK 25 (Gradle скачает сам через toolchain)
- Docker (через Colima: `colima start`)

## Сборка и тесты

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
./gradlew build
```

## Запуск на сервере

```bash
cp .env.example .env      # заполнить пароли
./gradlew :app:bootJar
docker compose up -d --build
docker compose ps         # оба сервиса должны быть healthy
```

Данные PostgreSQL хранятся в Docker volume `pgdata`; резервное копирование — средствами сервера.
