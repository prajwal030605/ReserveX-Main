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
  check|db-up|db-history|db-down|test-holds) ;;
  *) fail "Usage: $0 [start|check|stop|db-up|db-history|db-down|test-holds]" ;;
esac

compose=$(command -v docker-compose) || fail "Install the Homebrew docker-compose plugin."
ln -s "$compose" "$DOCKER_CONFIG/cli-plugins/docker-compose"
socket="$COLIMA_HOME/reservex/docker.sock"
export DOCKER_HOST="unix://$socket"

if [[ "${1:-check}" == test-holds ]]; then
  # Lima forwards just one loopback port. Never interrupt Compose to take it.
  [[ -S "$socket" ]] || fail "Run scripts/toolchain.sh start first."
  [[ -z "$(docker ps -q --filter publish=15432)" ]] || fail "Port 15432 is in use. Stop the ReserveX DB first."
  if lsof -nP -iTCP:15432 -sTCP:LISTEN >/dev/null; then
    fail "Port 15432 is in use. Stop the ReserveX DB first."
  fi
  # The cleanup sidecar would require a second forwarded port. JUnit closes this one-off container.
  export TESTCONTAINERS_RYUK_DISABLED=true
  export TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1
  JAVA_HOME=$(/usr/libexec/java_home -F -v 21) || fail "Install an OpenJDK 21 JDK."
  export JAVA_HOME
  cd api
  ./mvnw -B -ntp -Dreservex.test.colima=true -Dtest=ReservationIT,HoldExpiryIT,ExpiryWorkerIT,PaymentIT,PaymentRecoveryIT,AdmissionIT,CancellationIT,RefundRecoveryIT,RefundWorkerIT,ReportingIT,OperationsIT,ShowCancellationIT,AdminRecoveryIT,LiveSeatsIT \
    -Dreservex.test.buyers="${RESERVEX_TEST_BUYERS:-100}" test
  [[ -z "$(docker ps -aq --filter label=reservex.test=holds)" ]] || fail "Check the test container cleanup."
  exit 0
fi

if [[ "${1:-check}" == db-* ]]; then
  [[ -S "$socket" ]] || fail "ReserveX Docker is unavailable. Run scripts/toolchain.sh start and retry."
  # Spring reads only the two files in db/. The administrator password stays outside it.
  umask 077
  secrets="$HOME/.reservex/db"
  admin="$HOME/.reservex/postgres-admin-password"
  credentials=("$admin" "$secrets/spring.datasource.password" "$secrets/spring.flyway.password")
  if [[ "$1" == db-up && ! -e "$secrets" && ! -e "$admin" ]]; then
    volumes=$(docker volume ls -q --filter label=com.docker.compose.project=reservex)
    [[ -z "$volumes" ]] || fail "Existing ReserveX data found. Restore the original credentials first."
    mkdir "$secrets"
    for file in "${credentials[@]}"; do
      openssl rand -hex 32 | tr -d '\n' > "$file"
    done
  fi
  for file in "${credentials[@]}"; do
    [[ -s "$file" ]] || fail "Missing local credential file $file. Restore it before continuing."
  done

  POSTGRES_PASSWORD=$(cat "$admin")
  export POSTGRES_PASSWORD
  db=(docker compose -p reservex -f infra/compose.yaml)
  if [[ "$1" == db-down ]]; then
    "${db[@]}" down
    exit 0
  fi
  if [[ "$1" == db-history ]]; then
    "${db[@]}" exec -T postgres psql -X -U postgres -d reservex -c \
      "SELECT version, description, installed_on, success
       FROM reservex.flyway_schema_history WHERE type = 'SQL' ORDER BY installed_rank"
    exit 0
  fi

  "${db[@]}" up -d --wait --wait-timeout 90
  RESERVEX_APP_PASSWORD=$(cat "$secrets/spring.datasource.password")
  RESERVEX_MIGRATION_PASSWORD=$(cat "$secrets/spring.flyway.password")
  export RESERVEX_APP_PASSWORD RESERVEX_MIGRATION_PASSWORD
  "${db[@]}" exec -T -e RESERVEX_APP_PASSWORD -e RESERVEX_MIGRATION_PASSWORD postgres \
    psql -X -v ON_ERROR_STOP=1 -U postgres -d reservex < infra/bootstrap.sql
  # The ticket key must survive API restarts. Never silently replace a key for issued tickets.
  ticket_key="$secrets/reservex.tickets.signing-key"
  if [[ ! -e "$ticket_key" ]]; then
    query=("${db[@]}" exec -T postgres psql -X -qAt -v ON_ERROR_STOP=1 -U postgres -d reservex)
    table=$("${query[@]}" -c "SELECT to_regclass('reservex.tickets')")
    if [[ -n "$table" ]]; then
      issued=$("${query[@]}" -c "SELECT EXISTS (SELECT FROM reservex.tickets)")
      [[ "$issued" == f ]] || fail "Restore the original ticket signing key before starting the API."
    fi
    openssl rand -hex 32 | tr -d '\n' > "$scratch/ticket-key"
    cp -n "$scratch/ticket-key" "$ticket_key"
  fi
  grep -Eq '^[[:xdigit:]]{64}$' "$ticket_key" || fail "Invalid local ticket signing key."
  echo "ReserveX development and test databases are ready."
  exit 0
fi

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
