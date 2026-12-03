// Runs headless Godot tests and judges each by its log, not only by the exit code: Godot often exits 0
// after a script error. A test fails when its log has a fatal line (script error, crash, null instance),
// when it times out or exits non-zero, or when the success line it must print is missing.
//
// Usage (inside withGodotBuilder, where `godot` is on PATH):
//   // One test:
//   godotTest(args: '--smoke-test', log: 'smoke_test.log', success: '[SMOKE TEST] complete', timeout: 180)
//
//   // Several at the same time in one container, each with its own log (failures are reported for all):
//   godotTest(parallel: [
//       [args: '--flight-test --group=flight', log: 'flight_flight.log', success: '[FLIGHT TEST] complete'],
//       [args: '--flight-test --group=walks',  log: 'flight_walks.log',  success: '[FLIGHT TEST] complete'],
//   ])
//
// Options of a test:
//   args      the project's own switches, after `--` on the godot command line
//   log       log file name inside logDir (required)
//   success   a line the log must contain (fixed string); omit to rely on errors and exit code only
//   timeout   seconds (default 300)
//   tail      how many last lines of the log to print (default 30)
// Options of the call:
//   parallel  list of tests (maps with the options above) to run at the same time
//   project   folder with project.godot (default: godotProjectDir())
//   logDir    where the logs go (default 'build/test_logs'); archive it in `post`
//   errors    extended regexp of fatal log lines, matched case-insensitively
//             (default 'SCRIPT ERROR|^ERROR:|FATAL|crash|segfault|null instance')
//   failures  extended regexp of lines that name a failed check (default 'FAILED'); when a test fails,
//             they are printed with the line before each, so the build log names the check even when
//             it is far above the tail
def call(Map args) {
    def tests = args.parallel ?: [args]
    def project = godotProjectDir(args)
    def logDir = (args.logDir ?: 'build/test_logs').toString()
    def errors = (args.errors ?: 'SCRIPT ERROR|^ERROR:|FATAL|crash|segfault|null instance').toString()
    def failures = (args.failures ?: 'FAILED').toString()

    def script = """
        set +e
        PROJECT=${shellQuote(project)}
        LOG_DIR=${shellQuote(logDir)}
        ERRORS=${shellQuote(errors)}
        FAILURES=${shellQuote(failures)}
        mkdir -p "\$LOG_DIR"
    """ + runTestFunction() +'\nPIDS=""\nSUMMARIES=""\n'
    for (test in tests) {
        if (!test.log) {
            error("godotTest: every test needs a 'log'")
        }
        def summary = shellQuote("${logDir}/${test.log}.summary")
        script += "run_test ${shellQuote(test.args ?: '')} ${shellQuote(test.log)} ${shellQuote(test.success ?: '')} " +
            "${test.timeout ?: 300} ${test.tail ?: 30} > ${summary} 2>&1 &\n" +
            "PIDS=\"\$PIDS \$!\"\nSUMMARIES=\"\$SUMMARIES \"${summary}\n"
    }
    script += '''
        FAILED=0
        for PID in $PIDS; do
            wait "$PID" || FAILED=1
        done
        for SUMMARY in $SUMMARIES; do
            cat "$SUMMARY"
        done
        exit $FAILED
    '''
    def names = []
    for (test in tests) {
        names << test.log
    }
    sh(label: "Godot tests: ${names.join(', ')}", script: script)
}

// run_test "<switches>" <log> "<success line>" <timeout, s> <tail lines>
// Switches are left unquoted on purpose: they are several arguments.
private String runTestFunction() {
    return '''
run_test() {
    timeout "$4" godot --headless --path "$PROJECT" -- $1 > "$LOG_DIR/$2" 2>&1
    EXIT_CODE=$?
    echo "=== $2 (last $5 lines) ==="
    tail -n "$5" "$LOG_DIR/$2" || true
    if grep -iqE "$ERRORS" "$LOG_DIR/$2"; then
        echo "!!! $2 FAILED: errors in the log !!!"
        grep -iE "$ERRORS" "$LOG_DIR/$2" | head -50
        print_failures "$2"
        return 1
    fi
    if [ "$EXIT_CODE" -ne 0 ]; then
        echo "!!! $2 FAILED: exit code $EXIT_CODE (124 means timeout) !!!"
        print_failures "$2"
        return 1
    fi
    if [ -n "$3" ] && ! grep -qF -- "$3" "$LOG_DIR/$2"; then
        echo "!!! $2 FAILED: the run did not finish, no '$3' in the log !!!"
        print_failures "$2"
        return 1
    fi
    echo "$2 passed"
}

# Failed checks with the line before each (a smoke test names itself on the line before "[-] FAILED")
print_failures() {
    if grep -qE "$FAILURES" "$LOG_DIR/$1"; then
        echo "--- failed checks in $1 (line numbers of the archived log) ---"
        grep -nE -B1 "$FAILURES" "$LOG_DIR/$1" | head -60
    fi
}
'''
}
