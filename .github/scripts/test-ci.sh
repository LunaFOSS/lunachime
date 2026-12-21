#!/usr/bin/env bash
# Exercise download and retry behavior without network access or a Gradle build.
set -euo pipefail
trap 'echo "CI script test failed at line $LINENO" >&2' ERR
scripts=$(realpath "$(dirname "$0")")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

# Supply a tiny runtime with a known digest. Simulate a rate limit followed by
# a successful download, and a corrupt cache followed by an invalid response.
cp "$scripts/prepare-robolectric.sh" .
jar=android-all-instrumented-example.jar
item=org/robolectric/android-all-instrumented/example/$jar
echo "$(printf 'good' | sha256sum | cut -d ' ' -f 1)  $item" > robolectric.sha256
sleep() { echo "$1" >> waits; }
curl() {
    local dest=${@: -2:1} url=${!#}
    echo "$url" >> fetches
    if [[ $url == https://maven-central.storage-download.googleapis.com/* ]]; then
        return 22
    fi
    printf '%s' "$payload" > "$dest"
}
export -f curl sleep
export payload=good
bash prepare-robolectric.sh cache > output 2>&1
[[ $(cat "cache/sdk/$jar") == good && $(wc -l < fetches) == 2 ]]
bash prepare-robolectric.sh cache > output 2>&1
[[ $(wc -l < fetches) == 2 ]]
echo corrupt > "cache/maven/$item"
if payload=bad bash prepare-robolectric.sh cache > output 2>&1; then
    echo 'Accepted an invalid runtime' >&2
    exit 1
fi
[[ $(cat "cache/maven/$item") == corrupt ]]
bash prepare-robolectric.sh cache > output 2>&1
[[ $(cat "cache/sdk/$jar") == good ]]

cat > gradlew <<'GRADLE'
#!/usr/bin/env bash
echo "$LUNA_MAVEN_MIRROR" >> attempts
if [[ $result == transient && $LUNA_MAVEN_MIRROR == false ]]; then exit 0; fi
echo 'Unrelated output containing HTTP status code 429'
echo '* What went wrong:'
case "$result" in
    transient) echo 'Could not GET artifact. Received status code 429 from server' ;;
    plugin) echo 'Plugin Repositories (could not resolve plugin artifact)' ;;
    test) echo 'There were failing tests.' ;;
    missing) echo 'Could not GET artifact. Received status code 404 from server' ;;
esac
echo '* Try:'
exit 42
GRADLE
chmod +x gradlew
result=transient bash "$scripts/ci-gradle.sh" :check > output 2>&1
[[ $(cat attempts) == $'true\nfalse' ]]
for result in plugin test missing; do
    : > attempts
    : > waits
    status=0
    result=$result bash "$scripts/ci-gradle.sh" :check > output 2>&1 || status=$?
    [[ $status == 42 ]]
    if [[ $result == plugin ]]; then
        [[ $(cat attempts) == $'true\nfalse\ntrue' && $(cat waits) == $'10\n30' ]]
    else
        [[ $(cat attempts) == true && ! -s waits ]]
    fi
done
echo 'CI download and retry tests passed.'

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
