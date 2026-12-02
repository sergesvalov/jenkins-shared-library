// Version of a Godot game build, written into export_presets.cfg (version/code and version/name) and into
// config/version of project.godot, so the game can show it.
//
// versionCode is the number of minutes from `epoch` (default 2024-01-01) to the last commit: it grows with
// every commit and does not depend on the build number, so a rebuild of the same commit gets the same
// code. The version name is config/version from project.godot plus that code, e.g. "1.2.1083520".
//
// Usage (after checkout):
//   def version = godotVersion()
//   echo "Version ${env.VERSION}, versionCode ${env.VERSION_CODE}"
//
// Options:
//   project  folder with project.godot (default: godotProjectDir())
//   epoch    unix time the code counts from (default 1704067200)
//
// Sets env.VERSION and env.VERSION_CODE; returns the version name.
def call(Map args = [:]) {
    def project = godotProjectDir(args)
    def epoch = args.epoch ?: 1704067200
    def code = sh(returnStdout: true, script: "echo \$(( (\$(git log -1 --format=%ct) - ${epoch}) / 60 ))").trim()
    def base = sh(returnStdout: true,
        script: "grep '^config/version=' ${shellQuote(project + '/project.godot')} | cut -d'\"' -f2 || true").trim()
    def version = base ? "${base}.${code}".toString() : code
    def presets = shellQuote(project + '/export_presets.cfg')
    def settings = shellQuote(project + '/project.godot')
    // The game can show the full version too: ProjectSettings 'application/config/version'.
    // Only the workspace copy changes; checkout restores project.godot on the next build.
    sh """
        if [ -f ${presets} ]; then
            sed -i -E 's|^version/code=.*|version/code=${code}|' ${presets}
            sed -i -E 's|^version/name=.*|version/name="${version}"|' ${presets}
        fi
        sed -i -E 's|^config/version=.*|config/version="${version}"|' ${settings}
    """
    env.VERSION_CODE = code
    env.VERSION = version
    return version
}
