# Jenkins Shared Library

[Русская версия](README.ru.md)

## What is this and why?

This library contains reusable pipeline functions (steps) for Jenkins CI. It allows you to keep your `Jenkinsfile`s short, declarative, and focused solely on the specific project logic, hiding all the "dirty" work (Docker containers, caches, builder hacks) under the hood.

### Requirements and Plugins

For the library to work, you must have the following plugins installed in your Jenkins (Manage Jenkins -> Plugins):
1. **Pipeline Utility Steps** — critically important, used by the `declarativePipeline` function to read configuration from `pipeline-config.yaml` (`readYaml`).
2. **SSH Agent Plugin** — used by the `deployDockerCompose` function to connect to remote servers via SSH without passing passwords in plain text.
3. **Docker Pipeline** (and Docker Engine installed on the Jenkins agent itself) — for building images (`buildAndPushDockerImage`) and running isolated agents (`withNodeBuilder`, `withAndroidBuilder`).

### Jenkins Setup

#### 1. Connecting the library
To use this library in all your projects:
1. Go to **Manage Jenkins -> System**.
2. Find the **Global Pipeline Libraries** section.
3. Add a new library:
   - **Name**: `your-library-name` (this is the exact name used in the `@Library('your-library-name')` call).
   - **Default version**: `main` (or default branch/tag).
   - Select **Git** (or GitHub) and provide the library's repository URL.
   - Specify the Credentials (SSH key) that has read access to this repository.

#### 2. Setting up global variables and credentials
Pipelines rely on a number of global environment variables and credentials that need to be set once at the global Jenkins level.
1. **Global variables** (Manage Jenkins -> System -> Global properties -> Environment variables):
   - `SERVER_USER` — username on the target server (e.g., `deploy_user`).
   - `REGISTRY_IP` — IP address or domain of your Docker registry (e.g., `192.168.x.x`).
2. **SSH Keys** (Manage Jenkins -> Credentials):
   - Create an **SSH Username with private key** with an ID exactly matching the `SERVER_USER` value.

---

## Reference Jenkinsfile

Full example: [`resources/Jenkinsfile.reference`](resources/Jenkinsfile.reference). A plain service with no
steps of its own — `declarativePipeline` + `pipeline-config.yaml` (below); everything else follows this order:

| Stage | What it does | Library steps |
|---|---|---|
| 1. Plan | what changed and which stages will run; the same `need*()` functions drive `when` | `printPlan`, `changedSinceLastSuccess` |
| 2. Checks | lint and tests in a container, secrets present on the server — a failure here touches nothing | `checkSecretsFile` |
| 3. Build | image to the registry | `buildAndPushIfChanged`, `buildAndPushDockerImage` |
| 4. DB backup | `pg_dump` seconds before a deploy with migrations | `backupPostgres` |
| 5. Deploy | docker compose on the server | `deployDockerCompose` |
| 6. Verify | containers (running, not restarting, not unhealthy, RestartCount not growing) and health → else UNSTABLE | `verifyDeployment` |
| 7. APK | only when `android/` changed; an APK failure does not fail the deploy | `withApkSigningKey`, `publishToApkRepo` |

Every Jenkinsfile sets `timeout`, `disableConcurrentBuilds()` and `buildDiscarder` in `options`.
New steps: `printPlan`, `checkSecretsFile`, `backupPostgres`, `verifyDeployment`, `publishToApkRepo` —
documented in [README.ru.md](README.ru.md) and in the header comment of each `vars/*.groovy`.

## Available Functions

To use the library functions, add an import at the very top of your `Jenkinsfile`:

```groovy
@Library('your-library-name') _
```

### `buildAndPushIfChanged`
Builds and pushes a Docker image only if it does not already exist in the registry (checks via `docker pull`). Useful for optimizing toolchain image builds. Supports automatic SHA1 calculation of the Dockerfile when tag is omitted.
**Usage example (named arguments, auto-computed tag):**
```groovy
buildAndPushIfChanged(
    image:      env.BUILDER_IMAGE,
    dockerfile: 'Dockerfile.android',
    label:      'Android Builder'
)
```
**Positional arguments:**
```groovy
buildAndPushIfChanged(env.NODE_IMAGE, env.NODE_IMAGE_TAG, 'Dockerfile.build', 'Node')
```

### `withNodeBuilder`
Runs the provided code block (Closure) inside an isolated Builder Docker container (Node.js). Automatically mounts the npm cache (via the `NPM_CACHE_VOLUME` volume) and runs the container as root to avoid permission issues.
**Usage example:**
```groovy
withNodeBuilder {
    sh 'npm ci --ignore-scripts'
    sh 'npm run build:web'
}
```

### `withAndroidBuilder`
Similar to `withNodeBuilder`, but runs the code block inside a Docker container for building Android apps. Mounts two caches at once: `NPM_CACHE_VOLUME` for npm and `GRADLE_CACHE_VOLUME` for Gradle.
**Usage example:**
```groovy
withAndroidBuilder {
    sh 'VITE_MODE=capacitor npm run build:cap'
    sh 'cd android && ./gradlew assembleRelease'
}
```

### `withApkSigningKey`
Runs a block with the Android release signing key, then deletes it. **The default way**: one common key for all projects, kept in OpenBao. The keystore, its password and the key alias come from Jenkins credentials that Jenkins fills from OpenBao — this library is public, so it contains **only credential IDs, never secrets**. Inside the block: `APK_KEYSTORE_FILE` (keystore restored into a private temp dir), `APK_KEYSTORE_PASSWORD` (also the key password), `APK_KEY_ALIAS`, and `APK_SIGNING` (`true`, or `false` when signing was skipped). Pass the secrets on by variable name (`docker run -e APK_KEYSTORE_PASSWORD`, `apksigner --ks-pass env:…`), never on a command line.
Options: `keystoreCredentialsId` (default `apk-keystore-base64`), `passwordCredentialsId` (`apk-sign-key`), `aliasCredentialsId` (`apk-key-alias`), `required` (default `true`: fail when the credentials are missing; `false`: build unsigned with a warning), `keyDir` (where the keystore is restored; must be visible to the build).
**Usage example (Gradle in a container):**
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
Gradle side (`app/build.gradle.kts`): a `release` signing config reading `APK_KEYSTORE_FILE`, `APK_KEYSTORE_PASSWORD` and `APK_KEY_ALIAS` from the environment.

### `withPersistentApkKey`
For a project that needs a key of its own (prefer the common key, `withApkSigningKey`). Runs a block with a **persistent** Android release key: the keystore is created once and kept in a Jenkins cache directory (never in git), so every build signs with the same key and a new APK installs over the old one. Its password comes from Jenkins credentials filled from OpenBao — the library holds **only credential IDs**. Inside the block: `APK_KEYSTORE_DIR` (mount it into the build container), `APK_KEYSTORE_FILE`, `APK_KEYSTORE_PASSWORD` (also the key password), `APK_KEY_ALIAS`.
The key: missing — created; opens with the password — used; opens only with `legacyPassword` — re-encrypted once with the password from OpenBao (the same key, a copy stays as `release.keystore.bak`, installed apps still update); opens with neither — the step fails and leaves the key alone (a new key means reinstalling the app on every phone; a person decides).
Options: `keyDir` and `alias` (required), `passwordCredentialsId` (default `apk-sign-key`), `fallbackCredentialsId` (used when the first one is missing or empty), `legacyPassword` (the key's former password — passed by the project, never defaulted here), `dname` (default `CN=<alias>`), `builderImage` (image with keytool, default `mingc/android-build-box:latest`).
**Usage example:**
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
Publishes a signed APK for an app's self-update: writes `latest.json` next to it (`versionName`, `versionCode` = the build number, size, sha256, build time, commit) and copies both to a directory on a server over SSH — under temporary names, then renamed, so an app never sees a half-copied APK. Hosts and users are passed by the project.
Options: `apk`, `host`, `user`, `credentialsId` (SSH key for `sshagent`), `remoteDir` (all required), `versionName` (default: from `android/app/build.gradle.kts`).
```groovy
publishApkForUpdate(apk: 'android/app/build/outputs/apk/release/myapp.apk',
    host: env.PROD_SERVER_IP, user: env.DEPLOY_USER, credentialsId: env.DEPLOY_USER, remoteDir: '/opt/myapp/downloads')
```

### `changedSinceLastSuccess`
Whether anything under a path changed since the job's last successful build (`true` on the first build). For skipping slow stages:
```groovy
when { expression { return params.BUILD_ANDROID || changedSinceLastSuccess('android') } }
```

### `removeRootOwnedPaths`
Removes build output that containers left as root (which the jenkins user can't delete and the next checkout would trip over), with a small container; never fails the build.
```groovy
post { always { removeRootOwnedPaths(dir: 'android', paths: ['build', 'app/build', '.gradle', '.kotlin']) } }
```

### `signAndroidApk`
Aligns (zipalign) and signs (apksigner) an Android APK. Accepts parameters as a Map.
**Usage example:**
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
Deploys an application via Docker Compose to a remote server over SSH, using the `sshagent` plugin. Pre-creates the directory on the server, copies the compose file there, and runs `docker compose up`. If `envVars` are provided, it generates a `.env.deploy` file on the remote server and runs compose with both `--env-file .env` and `--env-file .env.deploy`, ensuring the server's local `.env` is preserved.
**Usage example:**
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
Deploys static web assets (SPA, Telegram Mini App, HTML5 game, docs) to a remote server over SSH using `sshagent`.
By default, performs a **zero-downtime atomic directory swap** using a temporary staging folder: users browsing the website never encounter partially copied or mismatched JS/CSS bundles. Stale assets and hashed chunks from prior builds are cleanly removed.

**Usage example:**
```groovy
deployStaticWeb(
    source:    'web/build/dist/webapp',
    host:      env.PROD_SERVER_IP,
    user:      env.DEPLOY_USER,
    remoteDir: '/opt/bikes/web'
)
```

Options:
- `source` / `sourceDir`: local directory with built web assets (required).
- `host`: destination server IP or hostname (required).
- `user`: remote SSH username (required).
- `remoteDir`: destination directory on the server (required).
- `credentialsId`: SSH credentials ID in Jenkins (defaults to `user`).
- `atomic`: `true` (default: atomic staging swap) or `false` (direct in-place copy).
- `owner`: target `user:group` ownership (defaults to `${user}:${user}`).
- `useSudo`: `true` (default) or `false` (use `sudo` for directory creation and chown).

### `buildCapacitorAndroid`
Executes the full Android APK build cycle for Capacitor projects (Vite build, platform init, Gradle compilation, and signing). Wrapped in `withAndroidBuilder`.
The signed APK is named after the service: `<service_name>.apk` (from `env.SERVICE_NAME`); pass `apkName` to override.
**Usage example:**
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
Builds and immediately pushes a Docker image to the registry (including the `latest` tag).
**Usage example:**
```groovy
buildAndPushDockerImage(imageName: '192.168.x.x:5050/myapp', tag: 'v1.0.0')
```

### `dockerPush`
`docker push` with up to 5 attempts: Docker sometimes gets `connection reset by peer` from a plain-HTTP registry. All image steps of the library push through it.
**Usage example:**
```groovy
dockerPush('192.168.x.x:5050/myapp:v1.0.0')
```

### `cleanLocalDockerImages`
Removes local copies of Docker images to free up space on the Jenkins agent.
**Usage example (usually in a post { always { ... } } block):**
```groovy
cleanLocalDockerImages(imageName: '192.168.x.x:5050/myapp', tag: 'v1.0.0')
```

### `remoteDockerLogs`
Connects to a remote server over SSH and outputs the latest logs of a specified Docker container.
**Usage example:**
```groovy
remoteDockerLogs(containerName: 'my-bot', host: '192.168.x.x', user: 'deploy', credentialsId: 'my-ssh-key')
```

### `checkHttpEndpoint`
Sends an HTTP GET request to check service availability.
**Usage example:**
```groovy
checkHttpEndpoint(url: 'http://192.168.x.x:8000/api/health')
```

### `fixWorkspacePermissions`
Resets file permissions in the current Workspace to the user the Jenkins agent is running as.
**Usage example:**
```groovy
post { always { fixWorkspacePermissions() } }
```

---

### Godot games

Steps for Godot 4 games: tests, exports and the whole pipeline. Builds run inside the builder image (Godot, export templates, Android SDK, gdlint) built from the project's `Dockerfile.android`.

| Step | What it does |
|---|---|
| `godotPipeline(config)` | A game's whole Jenkinsfile: version, builder image, import, gdlint, quick tests (some in parallel), long tests at night or with `RUN_AI_TEST`, a signed APK, a Windows zip with `BUILD_WINDOWS` |
| `withGodotBuilder.prepare(image:, godotVersion:)` / `withGodotBuilder { }` | Builds the builder image only when the Dockerfile or the Godot version changed (tag `<version>-<Dockerfile sha1>`) and runs the body inside it |
| `godotImport()` | `godot --editor --quit` import; clears `.godot` except `.godot/imported`, so large textures are not recompressed on every build |
| `godotTest(...)` | Headless test; fails on an error in the log (SCRIPT ERROR, crash, null instance), a timeout, a non-zero exit or a missing success line. `parallel: [...]` runs several at once |
| `godotExport(preset:, output:)` | Exports with a preset and checks that the file appeared (Godot sometimes crashes on exit after exporting); `zip:` packs the folder |
| `godotVersion()` | versionCode = minutes from 2024-01-01 to the last commit, version = `config/version` + code; written to `export_presets.cfg` and `project.godot` (the game can show it), sets `env.VERSION`, `env.VERSION_CODE` |
| `gitTagRelease(tag:)` | Tags the built commit and pushes the tag with the job's checkout credentials; a failed push makes the build unstable, not failed. `godotPipeline(tagRelease: true)` tags every signed APK `v<version>` |
| `isNightly()` | The build was started by the timer (cron) |
| `godotProjectDir()`, `shellQuote(x)` | Project folder (`game` or the root) and shell quoting |

**Example (the whole Jenkinsfile):**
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
A project with stages of its own (e.g. a VR config check) composes its Jenkinsfile from the same steps: `withGodotBuilder { godotImport(); godotTest(...); godotExport(...) }`. All options are in the header comment of each `vars/godot*.groovy`.

---

## Pipeline Development Approaches

To support unique project requirements while maintaining standard pipelines, this library provides two main approaches for building your CI/CD: **Composition** (Manual) and **Dynamic** (Configuration-based).

### Approach 1: Composition (Manual Jenkinsfile)

If your project is highly non-standard, you can write a standard `Jenkinsfile` in your repository. Instead of starting from scratch, you construct your custom workflow using the low-level functions provided by this library.

**Key principles:**
1. **Build isolation**: Never build projects directly on the Jenkins host. Always use `withNodeBuilder` or `withAndroidBuilder`. This ensures the build doesn't depend on what is installed on the server.
2. **Caching**: The `with*Builder` wrappers automatically attach named volumes (`NPM_CACHE_VOLUME` and `GRADLE_CACHE_VOLUME`). This speeds up builds significantly.
3. **Security**: Hide your credentials. Pass only credentials IDs or paths to protected files.

**Example of a custom `Jenkinsfile` using library blocks:**

```groovy
@Library('your-library-name@main') _

pipeline {
    agent { label 'built-in' }
    
    stages {
        stage('Custom Build Engine') {
            steps {
                // Reuse the isolated environment wrapper
                withNodeBuilder {
                    sh 'npm run weird-build-process'
                }
            }
        }
        stage('Deploy') {
            steps {
                // Reuse the deployment function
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

### Approach 2: Dynamic Pipeline (The `declarativePipeline` standard)

The modern standard requires minimizing the `Jenkinsfile` in projects and moving logic into a universal `declarativePipeline()` step. Configuration is extracted to a `pipeline-config.yaml` file in the project root.

**`Jenkinsfile` (call):**
```groovy
@Library('your-library-name@main') _
declarativePipeline(agent: 'built-in')
```

#### Example `pipeline-config.yaml` configuration
**For a Docker-Compose project:**
```yaml
service_name: "myapp"
stack_type: "docker-compose"
target_cluster: "prod"
deploy:
  dir: "/opt/myapp"
healthcheck_url: "http://192.168.x.x:8125/health"
healthcheck_wait_seconds: 90   # optional: how long to wait for slow services to become healthy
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

**For a Capacitor project:**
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
*Note: Do not store secrets in `pipeline-config.yaml`. Credentials are automatically injected by Jenkins based on global variables.*

#### Extensibility and Inheritance (`custom_stages`)
If the standard `stack_type` template fits your project by 90%, you can use `custom_stages` in `pipeline-config.yaml` to inject, replace, or append specific steps without rewriting the pipeline.

Available insertion strategies:
* `insert_before: "Stage Name"` — Inject your stage before an existing one.
* `insert_after: "Stage Name"` — Inject your stage after an existing one.
* `replace: "Stage Name"` — Completely replace an existing standard stage.

**Example:**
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

#### Server-Side Validation & Dry-Run
To avoid breaking builds deep in the CI process, `declarativePipeline` has built-in early validation. Right at the start of the build, Jenkins validates your `pipeline-config.yaml` against a JSON Schema. If the configuration is invalid, the build fails immediately.

If you want to test how your pipeline will look without actually running the build or deploying, run the job in Jenkins with the **`VALIDATE_ONLY`** parameter. The pipeline will print the generated `Jenkinsfile` into the console and successfully finish.

---

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details. You are free to use, modify, and distribute this code, provided that you include the copyright notice and a link back to this repository.
