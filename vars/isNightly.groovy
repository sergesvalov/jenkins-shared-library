// Whether this build was started by the timer (a `cron` trigger), e.g. to run long tests only at night.
//
// Usage:
//   when { expression { return params.RUN_AI_TEST || isNightly() } }
def call() {
    return currentBuild.getBuildCauses('hudson.triggers.TimerTrigger$TimerTriggerCause').size() > 0
}
