// Runs `body` inside the Godot builder image (Godot, export templates, Android SDK, gdlint), so `godot`
// and `gdlint` are on PATH. The image is built from the project's Dockerfile with
// `--build-arg GODOT_VERSION=...` and pushed to the registry only when the Dockerfile or the Godot
// version changed (tag = <godotVersion>-<sha1 of the Dockerfile>, via buildAndPushIfChanged).
//
// Usage:
//   // Once per build, before the stages that need it (e.g. in a "Builder Image" stage):
//   withGodotBuilder.prepare(image: '192.168.0.222:5050/space-godot-builder', godotVersion: '4.7.2')
//
//   // Then in any stage:
//   withGodotBuilder {
//       godotImport()
//       godotTest(args: '--smoke-test', log: 'smoke_test.log', success: '[SMOKE TEST] complete')
//   }
//
//   // Or both in one call:
//   withGodotBuilder(image: env.BUILDER_IMAGE, godotVersion: '4.7.2') { sh 'godot --version' }
//
// Options (prepare and the first call):
//   image         registry/name of the builder image, without a tag (required)
//   godotVersion  passed to the Dockerfile as GODOT_VERSION (required)
//   dockerfile    default 'Dockerfile.android'
//   forceRebuild  rebuild even if the tag is in the registry (default: params.FORCE_REBUILD_IMAGES)
//   dockerArgs    arguments of docker.image().inside() (default '-u root')
//
// Sets env.GODOT_BUILDER_IMAGE to the full image:tag, e.g. for signAndroidApk(dockerImage: ...).
def call(Map args = [:], Closure body) {
    if (args.image) {
        prepare(args)
    }
    if (!env.GODOT_BUILDER_IMAGE) {
        error("withGodotBuilder: call withGodotBuilder.prepare(image: ..., godotVersion: ...) first")
    }
    docker.image(env.GODOT_BUILDER_IMAGE).inside(args.dockerArgs ?: '-u root') {
        body()
    }
}

def prepare(Map args) {
    def image = args.image ?: error("withGodotBuilder: 'image' is required")
    def godotVersion = args.godotVersion ?: error("withGodotBuilder: 'godotVersion' is required")
    def dockerfile = args.dockerfile ?: 'Dockerfile.android'
    def hash = sh(script: "sha1sum ${shellQuote(dockerfile)} | cut -c1-12", returnStdout: true).trim()
    def options = [
        image:      image.toString(),
        tag:        "${godotVersion}-${hash}".toString(),
        dockerfile: dockerfile.toString(),
        label:      "Godot ${godotVersion} builder".toString(),
        extraArgs:  "--build-arg GODOT_VERSION=${godotVersion}".toString(),
    ]
    if (args.containsKey('forceRebuild')) {
        options.forceRebuild = args.forceRebuild
    }
    def tag = buildAndPushIfChanged(options)
    env.GODOT_BUILDER_IMAGE = "${image}:${tag}".toString()
    return env.GODOT_BUILDER_IMAGE
}
