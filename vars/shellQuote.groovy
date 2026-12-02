// Quotes a value for a POSIX shell command line: wraps it in single quotes and escapes the quotes inside,
// so spaces, $ and quotes in names (e.g. an export preset "Windows Desktop") reach the command as they are.
//
// Usage:
//   sh "godot --headless --export-release ${shellQuote(preset)} ${shellQuote(output)}"
def call(value) {
    return "'" + value.toString().replace("'", "'\"'\"'") + "'"
}
