#!/usr/bin/env bash
set -euo pipefail
trap 'echo "CI script test failed at line $LINENO" >&2' ERR
scripts=$(realpath "$(dirname "$0")")
bash "$scripts/test-ci-downloads.sh"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

# Only an unexpired artifact from a successful verification of this exact commit is reusable.
export GITHUB_REPOSITORY=LunaFOSS/lunachime REPOSITORY_ID=42 GITHUB_SHA=abc GITHUB_RUN_ID=100 GITHUB_RUN_ATTEMPT=1
export GITHUB_OUTPUT="$work/result"
gh() {
    case "$*" in
        */ci.yml/runs*)
            echo '[{"workflow_runs":[
                {"id":11,"event":"pull_request","head_repository":{"id":42},"head_sha":"abc","status":"completed"},
                {"id":12,"event":"push","head_repository":{"id":33},"head_sha":"abc","status":"completed"},
                {"id":13,"event":"push","head_repository":{"id":42},"head_sha":"def","status":"completed"},
                {"id":9,"event":"push","head_repository":{"id":42},"head_sha":"abc","status":"completed","run_attempt":1},
                {"id":10,"event":"push","head_repository":{"id":42},"head_sha":"abc","status":"completed","run_attempt":2}
            ]}]' ;;
        */runs/9/attempts/1/jobs*)
            echo '{"jobs":[{"name":"Verify","conclusion":"success"}]}' ;;
        */runs/9/artifacts*)
            printf '{"artifacts":[{"name":"verified-release-1","id":3,"expired":%s}]}' "$expired" ;;
        */runs/10/attempts/2/jobs*)
            printf '{"jobs":[{"name":"Verify","conclusion":"%s"}]}' "$verification" ;;
        */runs/10/artifacts*)
            printf '{"artifacts":[{"name":"verified-release-1","id":1,"expired":false},{"name":"verified-release-2","id":2,"expired":%s}]}' "$expired" ;;
        *) return 1 ;;
    esac
}
export -f gh
verification=success expired=true bash "$scripts/reuse-verified-release.sh"
[[ ! -s $GITHUB_OUTPUT ]]
if verification=failure expired=false bash "$scripts/reuse-verified-release.sh" > output; then
    echo 'Accepted failed verification' >&2
    exit 1
fi
GITHUB_RUN_ATTEMPT=2 verification=failure expired=false bash "$scripts/reuse-verified-release.sh"
[[ ! -s $GITHUB_OUTPUT ]]
verification=success expired=false bash "$scripts/reuse-verified-release.sh"
[[ $(cat "$GITHUB_OUTPUT") == $'artifact-id=2\nrun-id=10' ]]
echo 'Artifact reuse tests passed.'
