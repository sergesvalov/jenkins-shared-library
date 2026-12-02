// Exports a Godot project with one of its export presets and checks that the file really appeared:
// Godot sometimes crashes on exit after the export is already written, so its exit code is not trusted.
//
// Usage (inside withGodotBuilder):
//   godotExport(preset: 'Android', output: 'build/space.apk', clean: ['build/space*.apk', 'build/space*.idsig'])
//   godotExport(preset: 'Windows Desktop', output: 'build/windows/space.exe', clean: ['build/windows'],
//               zip: 'build/space_windows.zip')
//
// Options:
//   preset   name of the preset in export_presets.cfg (required)
//   output   path of the exported file, relative to the workspace (required)
//   clean    paths or globs (relative to the workspace) to delete before the export
//   zip      pack the folder of `output` into this zip (relative to the workspace), files at its root
//   debug    true: --export-debug instead of --export-release
//   project  folder with project.godot (default: godotProjectDir())
//
// Returns `zip` if given, else `output`.
def call(Map args) {
    def preset = args.preset ?: error("godotExport: 'preset' is required")
    def output = args.output ?: error("godotExport: 'output' is required")
    def project = godotProjectDir(args)
    def mode = args.debug ? '--export-debug' : '--export-release'
    // Globs stay unquoted so the shell expands them
    def clean = ''
    for (path in (args.clean ?: [])) {
        clean += " ${path}"
    }

    echo "Exporting ${preset} to ${output}..."
    sh """
        set -e
        if ! grep -qF ${shellQuote('name="' + preset + '"')} ${shellQuote(project + '/export_presets.cfg')}; then
            echo ${shellQuote('Preset "' + preset + '" is not in ' + project + '/export_presets.cfg')}
            exit 1
        fi
        ${clean ? "rm -rf ${clean}" : ''}
        OUT="\$(pwd)/"${shellQuote(output)}
        rm -f "\$OUT"
        mkdir -p "\$(dirname "\$OUT")"
        (cd ${shellQuote(project)} && godot --headless ${mode} ${shellQuote(preset)} "\$OUT") || true
        if [ ! -f "\$OUT" ]; then
            echo ${shellQuote('Export failed: ' + output + ' is missing')}
            exit 1
        fi
    """
    if (args.zip) {
        sh """
            set -e
            ZIP="\$(pwd)/"${shellQuote(args.zip)}
            rm -f "\$ZIP"
            cd "\$(dirname ${shellQuote(output)})"
            zip -qr "\$ZIP" .
        """
        echo "Packed: ${args.zip}"
        return args.zip
    }
    return output
}
