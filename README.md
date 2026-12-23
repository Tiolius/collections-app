# Collections App

[English](#english) · [Русский](#русский)

## English

A web application for personal collections (games, books, music, etc.): collections, items, search, filters and value.
Multi-user, with password login; the interface is in Russian and English (switch in the header). Java 25 + Spring Boot + SQLite.
Runs in Docker. Open **http://localhost:47321** after starting the container.

### Running in Docker

#### Requirements
Docker with Compose and Buildx is required. The build runs inside Docker.
The first start takes a few minutes (dependencies are downloaded), later ones are faster.

#### Start
```sh
docker compose up -d --build
```

The application runs on port **47321** — open http://localhost:47321

To update manually, check out the stable release you want and run the same command.

#### Updates from the browser on Ubuntu

On the Docker host, install the update service once after manually checking out a version that includes it. This setup assumes the project is in `/opt/collections-app`, its data is in `/opt/collections-app/data`, and port 47321 remains bound to loopback. It uses the existing `docker-compose.override.yml` when present.

```sh
sudo sh packaging/docker-update/install.sh
```

As an administrator, open **Settings → About** to install an available stable release. GitHub Releases lists the source tags used by the updater. The service on the host builds it while the current container runs. It stops the container briefly to save a backup of the data and start the new version. If startup fails, it restores the previous image and data. The service stores the pre-update backup in `/var/lib/collections-app-update/backup`. After confirming the new version is running, it removes that backup and clears unused Docker build cache.

For troubleshooting, use `sudo journalctl -u collections-app-update`. If you recreate the container manually, include `/var/lib/collections-app-update/compose.yml` as the last Compose file, in addition to the base file and your usual override.

#### Stop
```sh
docker compose stop
```

Data is kept in the `data` folder between restarts.
`data/app.db` is the database, `data/images` holds item and collection pictures (an identical picture is stored once, the file name is its hash; which item refers to it is recorded in the database, so copy the `images` folder only together with `app.db`). For a backup, copy the whole `data` folder (preferably with the application stopped).

To move an existing installation, download a backup from **Settings → Backup** and restore it from the same section on the Docker deployment.

### Structure
```
src/main/java/app/
  App.java            entry point
  WebController.java  all pages and actions
  Repo.java           database access (SQL)
  Entry.java          a collection or an item
src/main/resources/
  application.properties  settings (port, database, picture size limit)
  schema.sql              tables
  templates/              HTML pages (Thymeleaf)
```

### Development without Docker
```
DATA_DIR=./data mvn spring-boot:run
```
In this mode the application is at http://localhost:8000 (the application's internal port).

### Port
From outside the application is available on port **47321**; inside the container it listens on port 8000.
To change the external port, change the first number in `docker-compose.yml` (`"47321:8000"`)
and open the new port in your browser. The Ubuntu updater expects port 47321.

### Publishing on the internet

By default, Collections App is available only on the server at `127.0.0.1:47321`. To access it through your own domain, follow these three steps.

1. **Set up your domain and HTTPS.** Point your domain to the server's IP address. Configure Caddy or nginx to accept HTTPS requests for your domain and forward them to the app at `127.0.0.1:47321`. HTTPS protects your password when you sign in.
2. **Configure the app.** In `docker-compose.yml`, add `COOKIE_SECURE: "true"` and `FORWARD_HEADERS: "native"` to the `environment` section of the `web` service. The first setting sends the login cookie only over HTTPS. The second lets the app see the visitor's IP address behind the proxy. Run `docker compose up -d` to apply the changes.
3. **Open the site using your domain.** Open ports `80` and `443` for Caddy or nginx. Keep the app's port `47321` accessible only on the server.

---

## Русский

Веб-приложение для учёта личных коллекций (игры, книги, музыка и т. п.): коллекции, объекты в них, поиск, фильтры и стоимость.
Многопользовательское, со входом по паролю; интерфейс на русском и английском (переключатель в шапке). Java 25 + Spring Boot + SQLite.
Приложение запускается в Docker. После запуска контейнера откройте **http://localhost:47321**.

### Запуск в Docker

#### Требования
Понадобится Docker с Compose и Buildx. Сборка идёт внутри Docker.
Первый запуск занимает несколько минут (скачиваются зависимости), следующие — быстрее.

#### Запуск
```sh
docker compose up -d --build
```

Приложение запускается на порту **47321** — откройте http://localhost:47321

Для ручного обновления переключитесь на нужный стабильный выпуск и выполните ту же команду.

#### Обновление из браузера на Ubuntu

Один раз установите службу на сервере Docker после ручного перехода на версию, в которой она есть. Настройка рассчитана на установку в `/opt/collections-app`, данные в `/opt/collections-app/data` и порт 47321 на loopback. При наличии `docker-compose.override.yml` служба применяет его при запуске.

```sh
sudo sh packaging/docker-update/install.sh
```

Администратор может установить доступный стабильный выпуск в **Настройки → О приложении**. В GitHub Releases публикуются теги исходного кода, из которых служба собирает обновления. Служба на сервере собирает его, пока текущий контейнер работает, затем останавливает контейнер для резервного копирования данных и запуска новой версии. При сбое запуска служба восстанавливает предыдущий образ и данные. Служба хранит копию перед обновлением в `/var/lib/collections-app-update/backup`. Когда новая версия подтверждает запуск, служба удаляет эту копию и очищает неиспользуемый кэш сборки Docker.

Журнал службы доступен по команде `sudo journalctl -u collections-app-update`. При ручном пересоздании контейнера подключайте `/var/lib/collections-app-update/compose.yml` последним после основного файла Compose и обычного файла переопределений.

#### Остановка
```sh
docker compose stop
```

Данные сохраняются в папке `data` между перезапусками.
В `data/app.db` — база, в `data/images` — картинки объектов и коллекций (одинаковая картинка хранится один раз, имя файла — её хеш; какой объект на неё ссылается, записано в базе, поэтому папку `images` копируйте только вместе с `app.db`). Резервная копия — скопируйте всю папку `data` (лучше при остановленном приложении).

Для переноса существующей установки скачайте резервную копию через **Настройки → Резервная копия** и восстановите её в том же разделе на Docker-установке.

### Структура
```
src/main/java/app/
  App.java            точка входа
  WebController.java  все страницы и действия
  Repo.java           работа с базой (SQL)
  Entry.java          коллекция или объект
src/main/resources/
  application.properties  настройки (порт, база, лимит картинки)
  schema.sql              таблицы
  templates/              HTML-страницы (Thymeleaf)
```

### Разработка без Docker
```
DATA_DIR=./data mvn spring-boot:run
```
В этом режиме приложение будет на http://localhost:8000 (внутренний порт приложения).

### Порт
Снаружи приложение доступно на порту **47321**; внутри контейнера оно слушает порт 8000.
Чтобы сменить внешний порт, поменяйте первое число в `docker-compose.yml` (`"47321:8000"`)
и откройте новый порт в браузере. Служба обновлений Ubuntu использует порт 47321.

### Публикация в интернете

По умолчанию Collections App доступно только на сервере по адресу `127.0.0.1:47321`. Чтобы открыть приложение через свой домен, выполни три шага.

1. **Настрой домен и HTTPS.** Направь домен на IP сервера. Настрой Caddy или nginx, чтобы он принимал HTTPS-запросы к домену и передавал их приложению на `127.0.0.1:47321`. HTTPS защищает пароль при входе.
2. **Настрой приложение.** В `docker-compose.yml` добавь в секцию `environment` сервиса `web` строки `COOKIE_SECURE: "true"` и `FORWARD_HEADERS: "native"`. Первая включает передачу сессии входа только по HTTPS, вторая позволяет приложению видеть IP посетителя за прокси. Примени изменения командой `docker compose up -d`.
3. **Открой сайт по домену.** Для Caddy или nginx открой порты `80` и `443`. Порт приложения `47321` оставь доступным только на сервере.
