# Wazzup Contacts

Веб-приложение для управления собеседниками Wazzup. В рамках приложения
контактом считается пользователь, с которым существует личный чат в WhatsApp,
Telegram, MAX. Пустые CRM-карточки без `chat_id` в список не попадают.
Сотрудник входит по номеру телефона, выполняет поиск, добавляет, редактирует и
удаляет контакты.

Приложение работает с двумя интерфейсами Wazzup:

- пользовательский API v3 — сотрудники и контакты;
- технический API v2 — OAuth, выгрузка сообщений и вебхуки новых диалогов.

Тексты сообщений используются только во время обработки выгрузки и не
сохраняются в SQLite. Из файла извлекаются имя, телефон, username, `chat_id` и
тип мессенджера.

## Возможности

- настройка API-ключа Wazzup через интерфейс;
- авторизация по телефону действующего сотрудника;
- загрузка всех контактов с пагинацией по 100 записей;
- показ только контактов, связанных с реальными личными чатами;
- отдельный поиск по имени и полному номеру либо его части по всему списку;
- сортировка контактов: сначала новые, от А до Я и от Я до А;
- фильтрация контактов по мессенджерам;
- создание, редактирование и удаление контактов;
- сохранение настоящего `chat_id` при редактировании Telegram и MAX;
- OAuth-подключение технического API;
- первоначальное создание контактов из истории переписок;
- защита от повторного создания контактов;
- ежедневная контрольная синхронизация;
- обработка новых диалогов через вебхук `message.add`.

Кнопка создания передаёт карточку контакта в Wazzup через `POST /v3/contacts`,
после чего отправляет сообщение «Здравствуйте!» через `POST /v3/message`.
Отправка первого сообщения создаёт диалог и возвращает настоящий `chatId`.

## Стек

| Часть | Технологии |
|---|---|
| Backend | Java 21, Spring Boot 4, Spring Web, Spring Data JPA, Spring Security |
| Frontend | React 19, TypeScript, Vite, Tailwind CSS |
| База данных | SQLite |
| Интеграция | Wazzup API v3, Technical API v2, OAuth 2.0 + PKCE |
| Сборка | Maven, npm, Docker Compose |
| Web-сервер | Nginx |

## Как работает синхронизация

```text
Первое подключение
    ├── OAuth технического API
    ├── выгрузка messages_dump с 2020 года
    ├── выделение отсутствующих chat_id
    └── помещение найденных записей в очередь ручной проверки

Дальнейшая работа
    ├── message.add → создание только отсутствующего контакта
    ├── дата последнего сообщения → обновляется из webhook и messages_dump
    ├── существующие имена никогда не меняются автоматически
    ├── неполные данные → очередь «Требуют проверки»
    └── раз в сутки → контрольная выгрузка последних двух дней
```

Контакт считается существующим при совпадении мессенджера и `chat_id` либо
телефона. Транспорт `tgapi` из технической выгрузки преобразуется в `telegram`.
Повторное добавление того же собеседника обновляет уже существующий контакт,
а одинаковые карточки с одним `chat_id` не дублируются в таблице.

`messages_dump` не считается справочником контактов и не используется для
переименования. Поле `user_name` из CSV не переносится в имя контакта. Основным
источником данных нового личного чата служит объект `recipient` вебхука
`message.add`. Если в нём нет `name` и `username`, запись можно проверить и
добавить вручную в интерфейсе.

Вебхуки обрабатываются в фоне. Повторная доставка одного события отсеивается по
`meta.idempotency_key`, поэтому она не создаёт дубликаты.

Для WhatsApp и Viber `chat_id` обычно является номером. Для Telegram и MAX это
внутренний идентификатор; телефон отображается только тогда, когда Wazzup его
передал. Одинаковые имена не объединяются автоматически, потому что они могут
принадлежать разным людям. При редактировании существующего контакта его
`chat_id`, мессенджер и ответственный сотрудник сохраняются без изменений.
Международные номера поддерживаются в формате до 15 цифр и не преобразуются
в российский формат.

## Быстрый запуск через Docker

Требования: Docker Engine и Docker Compose.

```bash
git clone https://github.com/kirzhq/wazzap-form.git
cd wazzap-form
cp .env.example .env
```

Заполнить `.env`:

```dotenv
APP_PORT=8080
WAZZUP_PARTNER_CLIENT_ID=
WAZZUP_PARTNER_EMAIL=
WAZZUP_PARTNER_PASSWORD=
WAZZUP_OAUTH_REDIRECT_URI=http://127.0.0.1
WAZZUP_TOKEN_ENCRYPTION_KEY=
WAZZUP_WEBHOOK_URL=
WAZZUP_WEBHOOK_SECRET=
WAZZUP_SYNC_ENABLED=false
SESSION_COOKIE_SECURE=false
```

`WAZZUP_TOKEN_ENCRYPTION_KEY` должен быть длинной случайной строкой. Он
используется для шифрования API-ключа v3 и OAuth-токенов в SQLite и не должен
меняться после подключения. Сгенерировать ключ и секрет webhook можно так:

```bash
openssl rand -hex 32
```

```bash
docker compose up -d --build
```

Открыть `http://localhost:8080`, указать пользовательский API-ключ v3, войти по
телефону сотрудника и подключить технический API в настройках. После первичной
настройки изменить API-ключ можно только в авторизованной сессии сотрудника.

```bash
docker compose ps
curl http://localhost:8080/api/health
docker compose logs --tail=200
```

Остановка:

```bash
docker compose down
```

SQLite хранится в именованном Docker volume. Команда `docker compose down -v`
удаляет базу, настройки и OAuth-токены, поэтому применяется только для полного
сброса.

## OAuth и адрес перенаправления

Wazzup принимает только зарегистрированный для `client_id` адрес
перенаправления. Для локальной авторизации можно использовать разрешённый адрес:

```dotenv
APP_PORT=80
WAZZUP_OAUTH_REDIRECT_URI=http://127.0.0.1
```

Для сервера следует зарегистрировать публичный HTTPS callback, например:

```dotenv
WAZZUP_OAUTH_REDIRECT_URI=https://contacts.example.ru/api/partner/oauth/callback
```

Frontend принимает `code` и `state`, backend проверяет `state`, обменивает код
на токены и автоматически обновляет access token через refresh token.

## Постоянная синхронизация на сервере

Для мгновенного добавления новых собеседников Wazzup должен иметь доступ к
публичному HTTPS endpoint:

```dotenv
WAZZUP_WEBHOOK_URL=https://contacts.example.ru/api/partner/webhook
WAZZUP_WEBHOOK_SECRET=<случайная строка из openssl rand -hex 32>
WAZZUP_SYNC_ENABLED=true
SESSION_COOKIE_SECURE=true
```

Backend создаёт недостающие подписки `message.add` и
`messages_dump.status_update`. Локальный `127.0.0.1` недоступен серверам Wazzup,
поэтому рабочим вебхукам требуется публичный домен с HTTPS.

Секрет автоматически добавляется в URL подписки как параметр `token`. Запросы
без корректного секрета отклоняются, а URL webhook исключён из access-логов
Nginx, чтобы значение не попадало в журналы.

## Установка на Ubuntu

Инструкция рассчитана на Ubuntu 22.04 LTS и 24.04 LTS. Java, Maven, Node.js и
SQLite отдельно устанавливать не требуется.

### 1. Установить Docker

```bash
sudo apt update
sudo apt install -y ca-certificates curl git
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg \
  -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc

echo \
  "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu \
  $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}") stable" \
  | sudo tee /etc/apt/sources.list.d/docker.list > /dev/null

sudo apt update
sudo apt install -y docker-ce docker-ce-cli containerd.io \
  docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker
sudo usermod -aG docker "$USER"
```

После добавления в группу `docker` нужно выйти из SSH-сессии и войти заново.

### 2. Установить приложение

```bash
sudo mkdir -p /opt/wazzup-contacts
sudo chown "$USER":"$USER" /opt/wazzup-contacts
git clone https://github.com/kirzhq/wazzap-form.git /opt/wazzup-contacts
cd /opt/wazzup-contacts
cp .env.example .env
nano .env
docker compose up -d --build
```

Если приложение публикуется напрямую на порту 8080:

```bash
sudo ufw allow OpenSSH
sudo ufw allow 8080/tcp
sudo ufw enable
```

Для production рекомендуется поставить перед приложением Caddy или Nginx,
включить HTTPS и проксировать домен на `127.0.0.1:8080`. В `.env` при этом нужно
установить `SESSION_COOKIE_SECURE=true`, а порт приложения не открывать наружу
в обход HTTPS-прокси.

### 3. Резервное копирование

В базе находятся настройки, зашифрованные токены и очередь проверки. Перед
обновлением рекомендуется сохранить SQLite-файл из Docker volume:

```bash
docker compose stop backend
docker compose cp backend:/data/wazzup.db ./wazzup-backup.db
docker compose start backend
```

Файл резервной копии содержит персональные данные и не должен попадать в Git.

### 4. Обновление

```bash
cd /opt/wazzup-contacts
git pull --ff-only
docker compose up -d --build
```

Обычное обновление не удаляет SQLite volume.

## Переменные окружения

| Переменная | Назначение |
|---|---|
| `APP_PORT` | Внешний порт приложения |
| `WAZZUP_PARTNER_CLIENT_ID` | Client ID технической интеграции |
| `WAZZUP_PARTNER_EMAIL` | Логин партнёрского кабинета |
| `WAZZUP_PARTNER_PASSWORD` | Пароль партнёрского кабинета |
| `WAZZUP_OAUTH_REDIRECT_URI` | Зарегистрированный OAuth redirect URI |
| `WAZZUP_TOKEN_ENCRYPTION_KEY` | Ключ шифрования API-ключа и OAuth-токенов |
| `WAZZUP_WEBHOOK_URL` | Публичный endpoint для вебхуков |
| `WAZZUP_WEBHOOK_SECRET` | Случайный секрет проверки входящих webhook |
| `WAZZUP_SYNC_ENABLED` | Включение фоновой синхронизации |
| `SESSION_COOKIE_SECURE` | Передача cookie сессии только по HTTPS |
| `DB_URL` | JDBC URL SQLite для backend |
| `SERVER_PORT` | Внутренний порт backend |

Пользовательский API-ключ v3 задаётся через интерфейс и хранится в SQLite в
зашифрованном виде.

## Безопасность production

- изменяющие запросы авторизованной части защищены CSRF-токеном; публичный
  вход сотрудника не зависит от предварительно созданной сессии;
- cookie сессии имеет `HttpOnly`, `SameSite=Lax` и в production — `Secure`;
- Nginx ограничивает размер входящего запроса;
- API-ключ v3, access token и refresh token шифруются AES-GCM;
- OAuth использует `state` и PKCE S256;
- webhook принимает события только с настроенным секретом и обрабатывает их
  асинхронно с защитой от повторов по `meta.idempotency_key`;
- внешние HTTP-запросы имеют таймауты, а CSV-выгрузка ограничена 100 МБ;
- frontend отправляет CSP, `X-Content-Type-Options`, `X-Frame-Options`,
  `Referrer-Policy` и `Permissions-Policy`.

Авторизация по одному номеру телефона реализована строго по исходному ТЗ, но
не заменяет полноценную многофакторную аутентификацию. Поэтому production-доступ
следует дополнительно ограничить корпоративной сетью, VPN или внешним SSO.

## Локальная разработка

Backend:

```bash
cd backend
./mvnw spring-boot:run
```

Frontend:

```bash
cd frontend
npm ci
npm run dev
```

Frontend доступен на `http://localhost:5173`; запросы `/api` проксируются на
backend.

## API приложения

| Метод и путь | Назначение | Доступ |
|---|---|---|
| `GET /api/health` | Проверка backend | Публичный |
| `GET /api/auth/csrf` | Получение CSRF-токена | Публичный |
| `PUT /api/settings/api-key` | Сохранение API-ключа v3 | Первичная настройка или сессия |
| `POST /api/auth/login` | Вход сотрудника | Публичный |
| `POST /api/auth/logout` | Выход | Сессия |
| `GET /api/contacts?name=&phone=` | Контакты и поиск | Сессия |
| `POST /api/contacts` | Создание контакта | Сессия |
| `PATCH /api/contacts/{id}` | Редактирование контакта | Сессия |
| `DELETE /api/contacts/{id}` | Удаление контакта | Сессия |
| `GET /api/partner/status` | Статус технического API | Сессия |
| `GET /api/partner/oauth/start` | Начало OAuth | Сессия |
| `POST /api/partner/oauth/complete` | Завершение OAuth | Сессия |
| `POST /api/partner/sync` | Контрольная синхронизация | Сессия |
| `GET /api/partner/pending-contacts` | Кандидаты для ручной проверки | Сессия |
| `POST /api/partner/pending-contacts/{id}/approve` | Подтвердить и добавить контакт | Сессия |
| `POST /api/partner/pending-contacts/{id}/dismiss` | Скрыть кандидата | Сессия |
| `POST /api/partner/webhook` | Приём событий Wazzup | Публичный |

Документация Wazzup:

- [OAuth](https://wazzup24.ru/help/api/auth-full/);
- [выгрузка сообщений](https://wazzup24.ru/help/api/messages/);
- [вебхуки](https://wazzup24.ru/help/api/webhooks/);
- [контакты API v3](https://wazzup24.ru/help/api-ru/rabota-s-kontaktami/).
