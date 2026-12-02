// Imports the assets of a Godot project headlessly (`godot --editor --quit`), so tests and exports start
// with every resource already imported.
//
// By default the .godot cache is cleared except .godot/imported: Godot compares each source file with
// the md5 stored there and does not recompress what has not changed. Large textures otherwise take
// minutes to compress on every build. Pass keepImported: false for a completely clean import.
//
// Usage (inside withGodotBuilder):
//   godotImport()
//   godotImport(project: 'game', keepImported: false)
//
// Options:
//   project       folder with project.godot (default: godotProjectDir())
//   keepImported  keep .godot/imported between builds (default true)
def call(Map args = [:]) {
    def project = godotProjectDir(args)
    def cache = shellQuote("${project}/.godot")
    if (args.containsKey('keepImported') && !args.keepImported) {
        sh "rm -rf ${cache}"
    } else {
        sh "if [ -d ${cache} ]; then find ${cache} -mindepth 1 -maxdepth 1 ! -name imported -exec rm -rf {} +; fi"
    }
    echo "Importing Godot assets in ${project}..."
    // || true: Godot may exit non-zero on quitting the editor after the import is done
    sh "godot --headless --path ${shellQuote(project)} --editor --quit || true"
}
