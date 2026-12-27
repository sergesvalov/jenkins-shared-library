# Jenkins Shared Library

Эта библиотека содержит переиспользуемые пайплайн-функции (steps) для Jenkins CI. Она позволяет сделать ваши `Jenkinsfile` короткими, декларативными и сфокусированными только на логике конкретного проекта, пряча всю "грязную" работу (Docker-контейнеры, кэши, хаки сборщиков) под капот.

## Требования и Плагины

Для работы библиотеки необходимо, чтобы в вашем Jenkins были установлены следующие плагины (Manage Jenkins -> Plugins):
1. **Pipeline Utility Steps** — критически важен, используется функцией `declarativePipeline` для чтения конфигурации из `pipeline-config.yaml` (`readYaml`).
2. **SSH Agent Plugin** — используется функцией `deployDockerCompose` для подключения к удаленным серверам по SSH без передачи паролей в открытом виде.
3. **Docker Pipeline** (и установленный Docker Engine на самом Jenkins-агенте) — для сборки образов (`buildAndPushDockerImage`) и запуска изолированных агентов (`withNodeBuilder`, `withAndroidBuilder`).

## Настройка Jenkins

### 1. Подключение библиотеки
Чтобы использовать эту библиотеку во всех ваших проектах:
1. Зайдите в **Manage Jenkins -> System**.
2. Найдите блок **Global Pipeline Libraries**.
3. Добавьте новую библиотеку:
   - **Name**: `your-library-name` (именно это имя используется в вызове `@Library('your-library-name')`).
   - **Default version**: `main` (или ветка/тег по умолчанию).
   - Выберите **Git** (или GitHub) и укажите URL репозитория библиотеки.
   - Укажите Credentials (SSH-ключ), у которого есть доступ на чтение этого репозитория.

### 2. Настройка глобальных переменных и доступов
Пайплайны полагаются на ряд глобальных переменных окружения и учетных данных, которые нужно задать один раз на уровне всего Jenkins.
1. **Глобальные переменные** (Manage Jenkins -> System -> Global properties -> Environment variables):
   - `SERVER_USER` — имя пользователя на целевом сервере (например, `deploy_user`).
   - `REGISTRY_IP` — IP-адрес или домен вашего Docker-реестра (например, `192.168.x.x`).
2. **SSH Ключи** (Manage Jenkins -> Credentials):
   - Создайте **SSH Username with private key** с ID, полностью совпадающим со значением `SERVER_USER`.

---

## Эталонный Jenkinsfile

Полный пример — [`resources/Jenkinsfile.reference`](resources/Jenkinsfile.reference). Простой сервис
без своих шагов — `declarativePipeline` + `pipeline-config.yaml` (ниже); всё остальное строится так:

| Шаг | Что делает | Шаги библиотеки |
|---|---|---|
| 1. План | что изменилось и какие шаги пойдут; те же функции `need*()` решают и `when` | `printPlan`, `changedSinceLastSuccess` |
| 2. Проверки | линтер и тесты в контейнере, секреты на сервере — падение здесь ничего не задевает | `checkSecretsFile` |
| 3. Сборка | образ в registry | `buildAndPushIfChanged`, `buildAndPushDockerImage` |
| 4. Бэкап БД | `pg_dump` за секунды до деплоя с миграциями | `backupPostgres` |
| 5. Деплой | docker compose на сервере | `deployDockerCompose` |
| 6. Проверка | контейнеры (запущен, не перезапускается, не unhealthy, RestartCount не растёт) и health → иначе UNSTABLE | `verifyDeployment` |
| 7. APK | только если менялся `android/`; сбой APK не роняет деплой | `withApkSigningKey`, `publishToApkRepo` |

Обязательно в каждом Jenkinsfile:

```groovy
options {
    timeout(time: 60, unit: 'MINUTES')
    disableConcurrentBuilds()
    buildDiscarder(logRotator(numToKeepStr: '25', artifactNumToKeepStr: '5'))
}
```

Номера в именах шагов («1. План», «2. Проверки»…) — чтобы в Blue Ocean и логе порядок читался сразу.
Секреты — только через credentials из OpenBao, в командах — по имени переменной окружения.

## Доступные функции

В вашем `Jenkinsfile` добавьте импорт в самом начале файла, чтобы использовать функции:

```groovy
@Library('your-library-name') _
```

### `printPlan`
План сборки в первом шаге: что изменилось и какие шаги пойдут (`run` — то же выражение, что в `when`).
```groovy
printPlan(changes: ['android/ изменён'], stages: [[name: '5. Деплой', run: needDeploy(), detail: env.DEPLOY_SERVER],
                                                 [name: '7. APK', run: needApk()]], description: env.VERSION)
```

### `checkSecretsFile`
Падает до деплоя, если на сервере нет (или пуст) файл секретов, который отрисовывает OpenBao-агент: иначе docker
создаст на его месте пустую папку и сервис стартует сломанным. `hint` печатается при ошибке.
```groovy
checkSecretsFile(host: env.DEPLOY_SERVER, user: env.SERVER_USER, path: '/opt/myapp/secrets/.env', hint: 'kv/apps/myapp в OpenBao')
```

### `backupPostgres`
`pg_dump -Fc` перед деплоем с миграциями, хранит последние `keep` (10) дампов в `/var/backups/predeploy/<db>`.
Без `container` — PostgreSQL хоста через `sudo -u postgres`, с `container` — `docker exec` от `POSTGRES_USER`.
Неудачный дамп роняет сборку. Возвращает путь к дампу.
```groovy
backupPostgres(host: env.DB_SERVER, user: env.SERVER_USER, database: 'myapp')
backupPostgres(host: env.DEPLOY_SERVER, user: env.SERVER_USER, database: 'myapp', container: 'myapp_db')
```

### `verifyDeployment`
Проверка после деплоя: два замера контейнеров по SSH (запущен, не перезапускается, healthcheck не `unhealthy`,
`starting` — ждёт; RestartCount между замерами не вырос) и HTTP-эндпоинт с таймаутом на запрос. Проблема —
хвост логов упавших контейнеров и UNSTABLE (`failBuild: true` — FAILURE). Опции: `healthCodes` ([200]),
`waitSeconds` (90), `intervalSeconds` (15). Возвращает список проблем.
```groovy
verifyDeployment(host: env.DEPLOY_SERVER, user: env.SERVER_USER, containers: ['myapp-backend'],
                 healthUrl: "http://${env.DEPLOY_SERVER}:8080/api/health")
```

### `publishToApkRepo`
Публикация подписанного APK в APK Repo (`POST /api/v1/apps/<appId>/upload`, токен — credential
`apk-publish-token`): витрина, из которой приложения обновляются сами. Неудача — UNSTABLE (APK остаётся в
артефактах), `failBuild: true` — FAILURE. `repoUrl` по умолчанию из `env.APK_REPO_URL`, `versionCode` — номер сборки.
```groovy
publishToApkRepo(apk: "app/build/outputs/apk/release/myapp-v${env.VERSION}.apk", appId: 'myapp',
                 title: 'My App', packageName: 'com.example.myapp', versionName: env.VERSION)
```

### `buildAndPushIfChanged`
Собирает и пушит Docker-образ только в том случае, если он еще не существует в реестре (проверка через `docker pull`). Полезно для оптимизации сборки toolchain-образов. Поддерживает автоматический подсчет SHA1-хэша Dockerfile, если тег не передан.
**Пример использования (именованные параметры, тег вычисляется сам):**
```groovy
buildAndPushIfChanged(
    image:      env.BUILDER_IMAGE,
    dockerfile: 'Dockerfile.android',
    label:      'Android Builder'
)
```
**Классический вызов:**
```groovy
buildAndPushIfChanged(env.NODE_IMAGE, env.NODE_IMAGE_TAG, 'Dockerfile.build', 'Node')
```

### `withNodeBuilder`
Запускает переданный блок кода внутри изолированного Docker-контейнера сборщика (Node.js). Автоматически пробрасывает кэш для npm (через volume `NPM_CACHE_VOLUME`) и запускает контейнер от root для избежания проблем с правами.
**Пример использования:**
```groovy
withNodeBuilder {
    sh 'npm ci --ignore-scripts'
    sh 'npm run build:web'
}
```

### `withAndroidBuilder`
Аналогично `withNodeBuilder`, но запускает блок кода внутри Docker-контейнера для сборки Android-приложений. Пробрасывает сразу два кэша: `NPM_CACHE_VOLUME` для npm и `GRADLE_CACHE_VOLUME` для Gradle.
**Пример использования:**
```groovy
withAndroidBuilder {
    sh 'VITE_MODE=capacitor npm run build:cap'
    sh 'cd android && ./gradlew assembleRelease'
}
```

### `withApkSigningKey`
Выполняет блок с ключом подписи Android-релиза и затем удаляет ключ. **Основной способ**: один общий ключ для всех проектов, хранится в OpenBao. Хранилище ключей, его пароль и алиас берутся из учётных данных Jenkins, которые Jenkins заполняет из OpenBao — библиотека публичная, поэтому в ней **только идентификаторы учётных данных, никаких секретов**. Внутри блока: `APK_KEYSTORE_FILE` (хранилище, восстановленное во временную папку с доступом только владельцу), `APK_KEYSTORE_PASSWORD` (он же пароль ключа), `APK_KEY_ALIAS` и `APK_SIGNING` (`true` или `false`, если подпись пропущена). Передавайте секреты по имени переменной (`docker run -e APK_KEYSTORE_PASSWORD`, `apksigner --ks-pass env:…`), а не в командной строке.
Параметры: `keystoreCredentialsId` (по умолчанию `apk-keystore-base64`), `passwordCredentialsId` (`apk-sign-key`), `aliasCredentialsId` (`apk-key-alias`), `required` (по умолчанию `true`: падать без учётных данных; `false`: собрать без подписи с предупреждением), `keyDir` (куда восстановить хранилище; должно быть видно сборке).
**Пример (Gradle в контейнере):**
```groovy
withApkSigningKey {
    sh '''
        docker run --rm -v "$PWD/android":/app -w /app \
            -v "$APK_KEYSTORE_FILE":/signing/release.keystore:ro \
            -e APK_KEYSTORE_FILE=/signing/release.keystore -e APK_KEYSTORE_PASSWORD -e APK_KEY_ALIAS \
            my-android-builder ./gradlew assembleRelease
    '''
}
```
Со стороны Gradle (`app/build.gradle.kts`): конфигурация подписи `release`, читающая `APK_KEYSTORE_FILE`, `APK_KEYSTORE_PASSWORD` и `APK_KEY_ALIAS` из окружения.

### `withPersistentApkKey`
Для проекта, которому нужен свой ключ (по умолчанию используйте общий — `withApkSigningKey`). Выполняет блок с **постоянным** ключом подписи Android-релиза: хранилище создаётся один раз и лежит в кеше Jenkins (не в git), поэтому все сборки подписаны одним ключом и новый APK ставится обновлением поверх старого. Пароль — из учётных данных Jenkins, которые заполняются из OpenBao; в библиотеке **только идентификаторы учётных данных**. Внутри блока: `APK_KEYSTORE_DIR` (смонтируйте в контейнер сборки), `APK_KEYSTORE_FILE`, `APK_KEYSTORE_PASSWORD` (он же пароль ключа), `APK_KEY_ALIAS`.
Ключ: нет — создаётся; открывается паролем — используется; открывается только `legacyPassword` — один раз перешифровывается паролем из OpenBao (ключ тот же, копия — `release.keystore.bak`, установленные приложения обновляются); не открывается ничем — шаг падает и ключ не трогает (с новым ключом приложение придётся переустановить на всех телефонах — решает человек).
Параметры: `keyDir` и `alias` (обязательные), `passwordCredentialsId` (по умолчанию `apk-sign-key`), `fallbackCredentialsId` (если первых нет или они пустые), `legacyPassword` (прежний пароль ключа — передаёт сам проект, здесь значения по умолчанию нет), `dname` (по умолчанию `CN=<alias>`), `builderImage` (образ с keytool, по умолчанию `mingc/android-build-box:latest`).
**Пример использования:**
```groovy
withPersistentApkKey(keyDir: "${env.WORKSPACE}/../myapp-caches/signing", alias: 'myapp') {
    sh '''
        docker run --rm -v "$PWD/android":/app -w /app -v "$APK_KEYSTORE_DIR":/signing:ro \
            -e APK_KEYSTORE_FILE=/signing/release.keystore -e APK_KEYSTORE_PASSWORD -e APK_KEY_ALIAS \
            my-android-builder ./gradlew assembleRelease
    '''
}
```

### `publishApkForUpdate`
Публикует подписанный APK для автообновления приложения: пишет рядом `latest.json` (`versionName`, `versionCode` = номер сборки, размер, sha256, время сборки, коммит) и копирует оба файла в каталог на сервере по SSH — под временными именами с последующим переименованием, так что приложение не увидит недокачанный APK. Адреса и пользователей передаёт проект.
Параметры: `apk`, `host`, `user`, `credentialsId` (SSH-ключ для `sshagent`), `remoteDir` (все обязательные), `versionName` (по умолчанию — из `android/app/build.gradle.kts`).
```groovy
publishApkForUpdate(apk: 'android/app/build/outputs/apk/release/myapp.apk',
    host: env.PROD_SERVER_IP, user: env.DEPLOY_USER, credentialsId: env.DEPLOY_USER, remoteDir: '/opt/myapp/downloads')
```

### `changedSinceLastSuccess`
Менялось ли что-то в каталоге с последней успешной сборки джобы (`true` на первой сборке). Чтобы пропускать долгие этапы:
```groovy
when { expression { return params.BUILD_ANDROID || changedSinceLastSuccess('android') } }
```

### `removeRootOwnedPaths`
Удаляет результаты сборки, оставленные контейнерами от root (их не может удалить пользователь jenkins, и на них споткнётся следующий checkout), маленьким контейнером; сборку никогда не роняет.
```groovy
post { always { removeRootOwnedPaths(dir: 'android', paths: ['build', 'app/build', '.gradle', '.kotlin']) } }
```

### `signAndroidApk`
Выравнивает (zipalign) и подписывает (apksigner) Android APK.
**Пример использования:**
```groovy
signAndroidApk(
    unsignedApk: 'android/app/build/outputs/apk/release/app-release-unsigned.apk',
    signedApk:   'android/app/build/outputs/apk/release/app-release.apk',
    keystore:    'keystore/release.keystore',
    storepass:   env.APK_KEYSTORE_PASSWORD,  // e.g. inside withApkSigningKey; never a literal
    keyalias:    'release',
    keypass:     env.APK_KEYSTORE_PASSWORD
)
```

### `deployDockerCompose`
Деплоит приложение через Docker Compose на удаленный сервер по SSH, используя плагин `sshagent`. Предварительно создает директорию на сервере, копирует туда compose-файл и запускает `docker compose up`. Если переданы `envVars`, генерирует файл `.env.deploy` на сервере и запускает контейнеры с ключами `--env-file .env --env-file .env.deploy`, чтобы не затирать локальный файл `.env` на сервере.
**Пример использования:**
```groovy
deployDockerCompose(
    credentialsId: 'my-ssh-key',
    user: 'deploy',
    host: '192.168.x.x',
    dir: '/opt/myapp',
    composeFile: 'compose.yml',
    envVars: [
        'DOCKER_IMAGE': '192.168.x.x:5050/myapp:latest'
    ]
)
```

### `deployStaticWeb`
Деплоит статический веб-сайт, SPA, Telegram Mini App или HTML5-игру на удаленный сервер по SSH через `sshagent`.
По умолчанию выполняет **атомарное переключение каталога (zero-downtime)** через промежуточный staging-каталог: пользователи сайта никогда не увидят наполовину скопированные или неконсистентные JS/CSS бандлы. Также полностью вычищает старые неиспользуемые чанки и ассеты от предыдущих сборок.

**Пример использования:**
```groovy
deployStaticWeb(
    source:    'web/build/dist/webapp',
    host:      env.PROD_SERVER_IP,
    user:      env.DEPLOY_USER,
    remoteDir: '/opt/bikes/web'
)
```

Параметры:
- `source` / `sourceDir`: локальный каталог с собранными файлами веб-приложения (обязательный).
- `host`: IP или хостнейм целевого сервера (обязательный).
- `user`: пользователь SSH (обязательный).
- `remoteDir`: каталог назначения на сервере (обязательный).
- `credentialsId`: ID SSH-ключа в Jenkins credentials (по умолчанию равен `user`).
- `atomic`: `true` (по умолчанию: атомарный своп через staging) или `false` (прямой scp).
- `owner`: владелец `user:group` для каталога (по умолчанию `${user}:${user}`).
- `useSudo`: `true` (по умолчанию) или `false` (использовать `sudo` при создании каталога и смене владельца).

### `buildCapacitorAndroid`
Выполняет полный цикл сборки Android APK для Capacitor-проектов (Vite-билд, инициализация, Gradle-компиляция и подпись). Обернуто в `withAndroidBuilder`.
Подписанный APK называется по имени сервиса: `<service_name>.apk` (из `env.SERVICE_NAME`); другое имя задаётся параметром `apkName`.
**Пример использования:**
```groovy
buildCapacitorAndroid(
    buildScript: 'VITE_MODE=capacitor npm run build:cap',
    keystore: 'keystore/release.keystore',
    storepass: env.APK_KEYSTORE_PASSWORD,
    keyalias: 'release',
    keypass: env.APK_KEYSTORE_PASSWORD
)
```

### `buildAndPushDockerImage`
Собирает и сразу пушит Docker-образ в реестр (включая тег `latest`). Упрощает стандартный флоу работы с Docker.
**Пример использования:**
```groovy
buildAndPushDockerImage(imageName: '192.168.x.x:5050/myapp', tag: 'v1.0.0')
```

### `dockerPush`
`docker push` с повторами, до 5 попыток: от реестра на обычном HTTP Docker иногда получает `connection reset by peer`. Через этот шаг отправляют образы все шаги библиотеки.
**Пример использования:**
```groovy
dockerPush('192.168.x.x:5050/myapp:v1.0.0')
```

### `cleanLocalDockerImages`
Удаляет локальные копии Docker-образов, чтобы освободить место на Jenkins-агенте.
**Пример использования (обычно в блоке post { always { ... } }):**
```groovy
cleanLocalDockerImages(imageName: '192.168.x.x:5050/myapp', tag: 'v1.0.0')
```

### `remoteDockerLogs`
Подключается к удаленному серверу по SSH и выводит последние логи указанного Docker-контейнера.
**Пример использования:**
```groovy
remoteDockerLogs(containerName: 'my-bot', host: '192.168.x.x', user: 'deploy', credentialsId: 'my-ssh-key')
```

### `checkHttpEndpoint`
Отправляет HTTP GET запрос (через `curl` с агента) для проверки доступности сервиса.
**Пример использования:**
```groovy
checkHttpEndpoint(url: 'http://192.168.x.x:8000/api/health')
```

### `fixWorkspacePermissions`
Сбрасывает права файлов в текущем Workspace на пользователя, от имени которого работает Jenkins-агент.
**Пример использования:**
```groovy
post { always { fixWorkspacePermissions() } }
```

---

### Игры на Godot

Шаги для игр на Godot 4: тесты, экспорт и весь конвейер. Сборка идёт внутри образа сборщика (Godot, шаблоны экспорта, Android SDK, gdlint), который собирается из `Dockerfile.android` проекта.

| Шаг | Что делает |
|---|---|
| `godotPipeline(config)` | Весь Jenkinsfile игры: версия, образ сборщика, импорт, gdlint, быстрые тесты (часть параллельно), длительные — ночью или с `RUN_AI_TEST`, подписанный APK, по `BUILD_WINDOWS` — zip для Windows |
| `withGodotBuilder.prepare(image:, godotVersion:)` / `withGodotBuilder { }` | Собирает образ сборщика, только когда поменялся Dockerfile или версия Godot (тег `<версия>-<sha1 Dockerfile>`), и выполняет тело внутри него |
| `godotImport()` | Импорт ресурсов `godot --editor --quit`; кэш `.godot` чистится, кроме `.godot/imported`, — крупные текстуры не пережимаются на каждой сборке |
| `godotTest(...)` | Тест без окна; провал — ошибка в логе (SCRIPT ERROR, crash, null instance), таймаут, ненулевой код или нет строки успеха. `parallel: [...]` — несколько сразу |
| `godotExport(preset:, output:)` | Экспорт по пресету и проверка, что файл появился (Godot бывает падает на выходе уже после экспорта); `zip:` — упаковать папку |
| `godotVersion()` | versionCode = минуты от 2024-01-01 до последнего коммита, версия = `config/version` + код; пишет в `export_presets.cfg` и `project.godot` (игра может её показать), ставит `env.VERSION`, `env.VERSION_CODE` |
| `gitTagRelease(tag:)` | Ставит тег на собранный коммит и пушит его с учётными данными, с которыми задание забирает код; не запушилось — сборка нестабильная, а не упавшая. `godotPipeline(tagRelease: true)` ставит `v<версия>` на каждую подписанную APK |
| `isNightly()` | Сборка запущена по расписанию (cron) |
| `godotProjectDir()`, `shellQuote(x)` | Папка проекта (`game` или корень) и кавычки для shell |

**Пример (весь Jenkinsfile):**
```groovy
@Library('mylib@main') _
godotPipeline(
    builderImage:  '192.168.0.222:5050/space-godot-builder',
    godotVersion:  '4.7.2',
    nightly:       'H 3 * * *',
    tests:         [[args: '--smoke-test', log: 'smoke_test.log', success: '[SMOKE TEST] complete', timeout: 180]],
    parallelTests: [[args: '--flight-test --group=flight', log: 'flight_flight.log', success: '[FLIGHT TEST] complete'],
                    [args: '--flight-test --group=walks',  log: 'flight_walks.log',  success: '[FLIGHT TEST] complete']],
    longTests:     [[args: '--soak-test', log: 'soak.log', success: '[SOAK TEST] complete', timeout: 600]],
    android:       [apk: 'build/space.apk', clean: ['build/space*.apk', 'build/space*.idsig']],
    windows:       [exe: 'build/windows/space.exe', zip: 'build/space_windows.zip', clean: ['build/windows']],
    tagRelease:    true,
)
```
Проекту с особыми этапами (например, проверка VR-настроек) удобнее собрать свой Jenkinsfile из тех же шагов: `withGodotBuilder { godotImport(); godotTest(...); godotExport(...) }`. Все параметры — в комментарии в начале каждого `vars/godot*.groovy`.

---

## Подходы к разработке пайплайнов

Чтобы поддерживать уникальные требования проектов, сохраняя при этом стандартизацию пайплайнов, библиотека предоставляет два основных подхода: **Композиция** (ручной пайплайн) и **Динамический пайплайн** (на основе конфигурации).

### Подход 1: Композиция (Пересоздание пайплайна)

Если проект сильно нестандартный, вы можете полностью отказаться от обертки и написать обычный `Jenkinsfile` прямо в репозитории. Но вместо того, чтобы писать всё с нуля, вы строите свой кастомный процесс, используя низкоуровневые "кубики" (функции) из нашей библиотеки.

**Главные принципы:**
1. **Изоляция сборок**: Никогда не собирайте проекты прямо на хосте Jenkins. Всегда используйте `withNodeBuilder` или `withAndroidBuilder`.
2. **Кэширование**: Обертки `with*Builder` автоматически подключают именованные тома, что ускоряет сборку в десятки раз.
3. **Безопасность**: Передавайте только ID кредов или пути к защищенным файлам.

**Пример кастомного `Jenkinsfile` с использованием функций библиотеки:**

```groovy
@Library('your-library-name@main') _

pipeline {
    agent { label 'built-in' }
    
    stages {
        stage('Custom Build Engine') {
            steps {
                // Используем обертку для изоляции сборки
                withNodeBuilder {
                    sh 'npm run weird-build-process'
                }
            }
        }
        stage('Deploy') {
            steps {
                // Используем готовую функцию деплоя
                deployDockerCompose(
                    credentialsId: 'deploy_user', 
                    host: '10.0.0.1', 
                    dir: '/opt/app', 
                    composeFile: 'compose.yml'
                )
            }
        }
    }
}
```

---

### Подход 2: Динамический пайплайн (Стандарт `declarativePipeline`)

Новый стандарт требует минимизации `Jenkinsfile` в проектах и выноса логики в универсальный шаг `declarativePipeline()`. Конфигурация выносится в файл `pipeline-config.yaml` в корне проекта.

**Пример `Jenkinsfile` (вызов):**
```groovy
@Library('your-library-name@main') _
declarativePipeline(agent: 'built-in')
```

#### Пример конфигурации `pipeline-config.yaml`
**Для Docker-Compose проекта:**
```yaml
service_name: "myapp"
stack_type: "docker-compose"
target_cluster: "prod"
deploy:
  dir: "/opt/myapp"
healthcheck_url: "http://192.168.x.x:8125/health"
healthcheck_wait_seconds: 90   # необязательно: сколько ждать, пока медленный сервис станет healthy
images:
  - name: "myapp-backend"
    context: "./backend"
migrations:
  service: "backend"
  delay: 20
containers:
  - "myapp_backend"
  - "myapp_db"
envVars:
  - SECRET_KEY
  - DATABASE_URL
```

**Для Capacitor проекта:**
```yaml
service_name: "my-hybrid-app"
stack_type: "capacitor"
target_cluster: "prod"
deploy:
  host: "10.0.0.1"
  dir: "/opt/myapp"
features:
  - typecheck
  - tests
```
*В конфигурационном файле не должно быть никаких секретных ключей или паролей. Они подтягиваются Jenkins автоматически через глобальные переменные.*

#### Наследование и модификация (`custom_stages`)
Если базовый шаблон (`stack_type`) подходит вам на 90%, вы можете использовать `custom_stages` для внедрения, замены или добавления конкретных шагов без переписывания всего пайплайна.

Доступные стратегии:
* `insert_before: "Имя стадии"` — Вставить шаг до стандартного.
* `insert_after: "Имя стадии"` — Вставить шаг после стандартного.
* `replace: "Имя стадии"` — Полностью заменить стандартный шаг.

**Пример:**
```yaml
service_name: "myapp"
stack_type: "capacitor"
custom_stages:
  - name: "Custom Security Scan"
    insert_before: "Test"
    steps: |
      script {
          echo "Running custom security scan..."
          sh 'npm run scan'
      }
```

#### Серверная валидация и сухой прогон (Dry-Run)
Чтобы ошибки конфигурации отлавливались как можно раньше, `declarativePipeline` оснащен встроенной серверной проверкой. В самом начале сборки Jenkins валидирует ваш `pipeline-config.yaml` по JSON Schema. Если описание содержит ошибку, сборка падает немедленно.

Если вы хотите проверить, как будет выглядеть сгенерированный пайплайн без фактической сборки и деплоя, запустите джобу с параметром **`VALIDATE_ONLY`**. Пайплайн распечатает `Jenkinsfile` в логи и успешно завершится.

---

## Лицензия

Этот проект распространяется под лицензией MIT — подробности смотрите в файле [LICENSE](LICENSE). Вы можете свободно использовать, изменять и распространять этот код при условии, что вы сохраните уведомление об авторских правах и добавите ссылку на этот репозиторий.