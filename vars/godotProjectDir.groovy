// Folder of a Godot project in the workspace: `project` if given, else 'game' when game/project.godot
// exists, else the workspace root. Used by the other godot* steps.
//
// Usage:
//   def dir = godotProjectDir()                // 'game' or '.'
//   def dir = godotProjectDir(project: 'client')
def call(Map args = [:]) {
    if (args.project) {
        return args.project.toString()
    }
    return fileExists('game/project.godot') ? 'game' : '.'
}
