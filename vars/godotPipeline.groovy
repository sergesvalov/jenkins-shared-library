// The whole pipeline of a Godot game from one config: version, builder image, asset import, gdlint, quick
// tests (some in parallel), long tests at night, a signed Android APK and, on request, a Windows zip.
// Built from the godot* steps of this library; a project with special needs composes those steps itself.
//
// Usage (the whole Jenkinsfile):
//   @Library('mylib@main') _
//   godotPipeline(
//       builderImage: '192.168.0.222:5050/space-godot-builder',
//       godotVersion: '4.7.2',
//       nightly:      'H 3 * * *',
//       tests:        [[args: '--smoke-test', log: 'smoke_test.log', success: '[SMOKE TEST] complete', timeout: 180]],
//       parallelTests: [
//           [args: '--flight-test --group=flight', log: 'flight_flight.log', success: '[FLIGHT TEST] complete'],
//           [args: '--flight-test --group=walks',  log: 'flight_walks.log',  success: '[FLIGHT TEST] complete'],
//       ],
//       longTests:    [[args: '--soak-test', log: 'soak.log', success: '[SOAK TEST] complete', timeout: 600]],
//       android:      [apk: 'build/space.apk', clean: ['build/space*.apk', 'build/space*.idsig']],
//       windows:      [exe: 'build/windows/space.exe', zip: 'build/space_windows.zip', clean: ['build/windows']],
//       tagRelease:   true,
//   )
//
// Config:
//   builderImage   registry/name of the builder image without a tag (required), see withGodotBuilder
//   godotVersion   Godot version for the builder image (required)
//   dockerfile     of the builder image (default 'Dockerfile.android')
//   project        folder with project.godot (default: godotProjectDir())
//   agent          agent label (default 'built-in')
//   timeoutMinutes whole build (default 60)
//   nightly        cron of the nightly build, e.g. 'H 3 * * *' (default: none)
//   lint           folder for gdlint (default '<project>/scripts'); false — no lint stage
//   tests          tests run one after another on every build (see godotTest)
//   parallelTests  tests run at the same time after them
//   longTests      tests run only at night or with the RUN_AI_TEST parameter
//   android        [preset: 'Android', apk: path (required), clean: [...], sign: true]; omit for no APK.
//                  The APK is signed with the shared key (withApkSigningKey + signAndroidApk)
//   windows        [preset: 'Windows Desktop', exe: path (required), zip: path, clean: [...]];
//                  built only with the BUILD_WINDOWS parameter
//   tagRelease     true: after a signed APK, tag the commit v<version> and push the tag (gitTagRelease);
//                  the game shows that version (godotVersion writes it into project.godot)
//   archive        artifacts to keep (default 'build/*.apk, build/*.zip, build/test_logs/*.log')
//
// Parameters of the job: BUILD_WINDOWS, RUN_AI_TEST, FORCE_REBUILD_IMAGES.
def call(Map cfg) {
    if (!cfg.builderImage || !cfg.godotVersion) {
        error("godotPipeline: 'builderImage' and 'godotVersion' are required")
    }
    def android = cfg.android ?: [:]
    def windows = cfg.windows ?: [:]
    def lint = cfg.containsKey('lint') ? cfg.lint : true

    pipeline {
        agent { label "${cfg.agent ?: 'built-in'}" }
        options {
            timeout(time: cfg.timeoutMinutes ?: 60, unit: 'MINUTES')
            disableConcurrentBuilds()
            buildDiscarder(logRotator(numToKeepStr: '30'))
        }
        triggers {
            cron(cfg.nightly ? cfg.nightly.toString() : '')
        }
        parameters {
            booleanParam(name: 'BUILD_WINDOWS', defaultValue: false, description: 'Build the Windows Desktop version (zip)')
            booleanParam(name: 'RUN_AI_TEST', defaultValue: false,
                description: 'Run the long tests as well; the nightly build always runs them, quick tests run on every commit')
            booleanParam(name: 'FORCE_REBUILD_IMAGES', defaultValue: false, description: 'Rebuild the builder image even if its Dockerfile is unchanged')
        }
        stages {
            stage('Source Checkout') {
                steps {
                    checkout scm
                    script {
                        env.GODOT_PROJECT = godotProjectDir(cfg)
                        env.GODOT_LINT = lint == false ? '' : (lint == true ? "${env.GODOT_PROJECT}/scripts" : lint.toString())
                        env.GODOT_QUICK_TESTS = (cfg.tests || cfg.parallelTests) ? 'true' : 'false'
                        env.GODOT_LONG_TESTS = cfg.longTests ? 'true' : 'false'
                        env.GODOT_ANDROID = android.apk ? 'true' : 'false'
                        env.GODOT_WINDOWS = windows.exe ? 'true' : 'false'
                        env.GODOT_TAG = (cfg.tagRelease && android.apk && android.sign != false) ? 'true' : 'false'
                        godotVersion(project: env.GODOT_PROJECT)
                        echo "Version ${env.VERSION}, versionCode ${env.VERSION_CODE}"
                    }
                }
            }

            stage('Builder Image') {
                steps {
                    script {
                        withGodotBuilder.prepare(image: cfg.builderImage, godotVersion: cfg.godotVersion,
                            dockerfile: cfg.dockerfile ?: 'Dockerfile.android')
                    }
                }
            }

            stage('Import Assets') {
                steps {
                    script {
                        withGodotBuilder {
                            sh 'mkdir -p build/test_logs'
                            godotImport(project: env.GODOT_PROJECT)
                        }
                    }
                }
            }

            stage('Lint') {
                when { expression { return env.GODOT_LINT != null && env.GODOT_LINT != '' } }
                steps {
                    script {
                        withGodotBuilder {
                            sh "gdlint ${shellQuote(env.GODOT_LINT)}"
                        }
                    }
                }
            }

            stage('Quick Tests') {
                when { expression { return env.GODOT_QUICK_TESTS == 'true' } }
                steps {
                    script {
                        withGodotBuilder {
                            for (test in (cfg.tests ?: [])) {
                                godotTest(test + [project: env.GODOT_PROJECT])
                            }
                            if (cfg.parallelTests) {
                                godotTest(parallel: cfg.parallelTests, project: env.GODOT_PROJECT)
                            }
                        }
                    }
                }
            }

            stage('Long Tests') {
                when { expression { return env.GODOT_LONG_TESTS == 'true' && (params.RUN_AI_TEST || isNightly()) } }
                steps {
                    script {
                        withGodotBuilder {
                            for (test in cfg.longTests) {
                                godotTest(test + [project: env.GODOT_PROJECT])
                            }
                        }
                    }
                }
            }

            stage('Android APK') {
                when { expression { return env.GODOT_ANDROID == 'true' } }
                steps {
                    script {
                        withGodotBuilder {
                            godotExport(preset: android.preset ?: 'Android', output: android.apk, clean: android.clean,
                                project: env.GODOT_PROJECT)
                        }
                        if (android.sign != false) {
                            withApkSigningKey {
                                signAndroidApk(apk: android.apk, dockerImage: env.GODOT_BUILDER_IMAGE)
                            }
                            echo "Android APK ${env.VERSION} signed: ${android.apk}"
                        }
                    }
                }
            }

            stage('Release Tag') {
                when { expression { return env.GODOT_TAG == 'true' } }
                steps {
                    script {
                        gitTagRelease(tag: "v${env.VERSION}")
                    }
                }
            }

            stage('Windows Build') {
                when { expression { return env.GODOT_WINDOWS == 'true' && params.BUILD_WINDOWS } }
                steps {
                    script {
                        withGodotBuilder {
                            godotExport(preset: windows.preset ?: 'Windows Desktop', output: windows.exe, zip: windows.zip,
                                clean: windows.clean, project: env.GODOT_PROJECT)
                        }
                    }
                }
            }
        }
        post {
            always {
                archiveArtifacts artifacts: cfg.archive ?: 'build/*.apk, build/*.zip, build/test_logs/*.log',
                    fingerprint: true, allowEmptyArchive: true
            }
        }
    }
}
