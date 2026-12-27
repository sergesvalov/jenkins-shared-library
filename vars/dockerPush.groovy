/**
 * docker push with retries. The registry speaks plain HTTP, but Docker tries HTTPS first and a small share of
 * those connections is reset before Docker can fall back ("connection reset by peer"), which used to fail
 * the whole build. Layers that are already in the registry are skipped, so a retry is cheap.
 *
 *   dockerPush('192.168.x.x:5050/myapp:v1.0.0')
 *
 * Fails the step with docker's exit code after `attempts` (default 5) tries, `pause` seconds (default 3) apart.
 */
def call(image, int attempts = 5, int pause = 3) {
    sh(label: "docker push ${image}", script: """#!/bin/sh
        image=${shellQuote(image)}
        n=1
        while :; do
            code=0
            docker push "\$image" || code=\$?
            [ "\$code" -eq 0 ] && exit 0
            if [ "\$n" -ge ${attempts} ]; then
                echo "docker push failed after \$n attempts: \$image"
                exit "\$code"
            fi
            echo "docker push failed (attempt \$n of ${attempts}), retrying in ${pause} s..."
            n=\$((n + 1))
            sleep ${pause}
        done
    """)
}
