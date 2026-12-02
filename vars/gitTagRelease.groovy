// Tags the built commit and pushes the tag, so a build found on a device (its version) leads back to its
// commit. A rebuild of the same commit pushes the same tag again, which changes nothing.
// A failed push marks the build unstable instead of failing it: the build itself is fine.
//
// Usage (after checkout):
//   gitTagRelease(tag: "v${env.VERSION}")
//
// Options:
//   tag            tag name (required)
//   credentialsId  credentials allowed to push: username + token for an https remote, SSH key for an
//                  ssh one (default: the credentials of the job's checkout)
//   failBuild      true: fail the build when the tag can not be pushed (default false)
//
// Returns true when the tag is on the remote.
def call(Map args) {
    def tag = args.tag ?: error("gitTagRelease: 'tag' is required")
    def credentialsId = args.credentialsId ?: checkoutCredentials()
    def failBuild = args.failBuild ?: false

    sh "git tag -f ${shellQuote(tag)}"
    def push = "git push origin ${shellQuote('refs/tags/' + tag)}"
    def remote = sh(returnStdout: true, script: 'git remote get-url origin').trim()
    def ok = false
    try {
        if (!credentialsId) {
            sh push
        } else if (remote.startsWith('http')) {
            withCredentials([gitUsernamePassword(credentialsId: credentialsId)]) {
                sh push
            }
        } else {
            sshagent(credentials: [credentialsId]) {
                sh "GIT_SSH_COMMAND='ssh -o StrictHostKeyChecking=accept-new' ${push}"
            }
        }
        ok = true
        echo "gitTagRelease: ${tag} pushed"
    } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException err) {
        throw err // an aborted build stays aborted
    } catch (err) {
        def msg = "gitTagRelease: could not push ${tag} (${err.message}); the credentials " +
            "${credentialsId ?: '(none)'} need write access to ${remote}"
        if (failBuild) {
            error(msg)
        }
        unstable(msg)
    }
    return ok
}

// The credentials the job checked the code out with, or null.
private String checkoutCredentials() {
    try {
        return scm.userRemoteConfigs[0].credentialsId
    } catch (ignored) {
        return null
    }
}
