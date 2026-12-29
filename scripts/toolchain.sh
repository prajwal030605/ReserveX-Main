#!/usr/bin/env bash
# Local macOS checks. All version and Docker settings live in this process.
set -euo pipefail

fail() {
  echo "$*" >&2
  exit 1
}

cd "$(dirname "${BASH_SOURCE[0]}")/.."
[[ "$(pwd -P)" == "$(git rev-parse --show-toplevel)" ]] || fail "Open the dedicated ReserveX repository."

scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT

# Keep Colima away from any existing Docker Desktop context and credentials.
unset DOCKER_HOST DOCKER_CONTEXT DOCKER_CERT_PATH DOCKER_TLS DOCKER_TLS_VERIFY
export COLIMA_HOME="$HOME/.reservex/colima"
export LIMA_HOME="$COLIMA_HOME/_lima"
export DOCKER_CONFIG="$scratch/docker"
mkdir -p "$DOCKER_CONFIG/cli-plugins"

case "${1:-check}" in
  start)
    # Apply the port rule to this project's VM only. Preserve any manual edits.
    mkdir -p "$LIMA_HOME/_config"
    rules="$LIMA_HOME/_config/override.yaml"
    if [[ ! -e "$rules" ]]; then
      cp -n infra/lima-override.yaml "$rules"
    fi
    cmp -s infra/lima-override.yaml "$rules" || fail "Review the different ReserveX port rules in $rules."
    colima start reservex --runtime docker --vm-type vz --cpus 2 --memory 2 \
      --disk 4 --root-disk 6 --mount none --port-forwarder none \
      --activate=false --ssh-config=false --binfmt=false
    exit 0
    ;;
  stop)
    colima stop reservex
    exit 0
    ;;
  check) ;;
  *) fail "Usage: $0 [start|check|stop]" ;;
esac

JAVA_HOME=$(/usr/libexec/java_home -F -v 21) || fail "Install an OpenJDK 21 JDK."
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
cat > "$scratch/Probe.java" <<'JAVA'
class Probe {
    public static void main(String[] args) {
        if (Runtime.version().feature() != 21) throw new AssertionError("Expected Java 21");
        System.out.println("Java " + Runtime.version() + " compiled and ran a test class.");
    }
}
JAVA
javac -version
javac --release 21 -d "$scratch" "$scratch/Probe.java"
java -cp "$scratch" Probe

version=$(cat .nvmrc)
node_bin="${NVM_DIR:-$HOME/.nvm}/versions/node/v$version/bin"
if [[ -x "$node_bin/node" ]]; then
  export PATH="$node_bin:$PATH"
fi
[[ "$(node --version)" == "v$version" ]] || fail "Run nvm install from the ReserveX root to get Node $version."
echo "Node v$version"
printf 'npm '
npm --version

compose=$(command -v docker-compose) || fail "Install the Homebrew docker-compose plugin."
ln -s "$compose" "$DOCKER_CONFIG/cli-plugins/docker-compose"
socket="$COLIMA_HOME/reservex/docker.sock"
export DOCKER_HOST="unix://$socket"
docker compose version
if [[ ! -S "$socket" ]] || ! docker version --format 'Docker client {{.Client.Version}}, engine {{.Server.Version}}'; then
  fail "ReserveX Docker is unavailable. Run scripts/toolchain.sh start and retry."
fi

# An isolated one-off service needs no host files, ports or network.
cd "$scratch"
cat > compose.yaml <<'YAML'
services:
  probe:
    image: busybox:1.37.0
    network_mode: none
    command: ["echo", "ReserveX container OK"]
YAML
project="reservex-check-$$"
docker compose -p "$project" -f compose.yaml config --quiet
output=$(docker compose -p "$project" -f compose.yaml run --rm -T probe)
[[ "$output" == "ReserveX container OK" ]] || fail "Unexpected container output."
remaining=$(docker ps -aq --filter "label=com.docker.compose.project=$project")
[[ -z "$remaining" ]] || fail "The test container was not removed."
echo "PASS — Java, Node, npm and Docker Compose. Test container removed."
