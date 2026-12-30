#!/usr/bin/env bash
# Disposable local demo. Build outside the working tree and never reuse a database.
set -euo pipefail
umask 077
cd "$(dirname "${BASH_SOURCE[0]}")/.."
fail() { echo "$*" >&2; exit 1; }
[[ "$(pwd -P)" == "$(git rev-parse --show-toplevel)" ]] || fail "Use the ReserveX repository."
[[ $# == 0 || ( $# == 1 && $1 == --monitor ) ]] || fail "Usage: scripts/demo.sh [--monitor]"

project="reservex-demo-$(openssl rand -hex 8)"
scratch=$(mktemp -d "${TMPDIR:-/tmp}/reservex-demo.XXXXXXXX")
stack=(docker compose --env-file /dev/null -f infra/demo/compose.yaml -p "$project")
ports=(4180)
unset COMPOSE_PROFILES
export DEMO_PROFILES=local
if [[ $# == 1 ]]; then
  stack+=(--profile monitoring)
  ports+=(3300)
  export DEMO_PROFILES=local,monitoring
fi

cleanup() {
  trap - EXIT INT TERM
  if [[ -n ${bridge:-} ]]; then kill "$bridge" 2>/dev/null || true; fi
  if [[ -n ${created:-} ]]; then
    "${stack[@]}" down --volumes --timeout 10 || echo "Check leftover project $project" >&2
  fi
  rm -rf -- "$scratch"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

if [[ $(uname -s) == Darwin ]]; then
  export JAVA_HOME
  JAVA_HOME=$(/usr/libexec/java_home -F -v 21)
  export PATH="$JAVA_HOME/bin:$HOME/.nvm/versions/node/v$(cat .nvmrc)/bin:$PATH"
  unset DOCKER_CONTEXT DOCKER_CERT_PATH DOCKER_TLS DOCKER_TLS_VERIFY
  export COLIMA_HOME="$HOME/.reservex/colima"
  export LIMA_HOME="$COLIMA_HOME/_lima"
  export DOCKER_CONFIG="$scratch/docker"
  export DOCKER_HOST="unix://$COLIMA_HOME/reservex/docker.sock"
  [[ -S "$COLIMA_HOME/reservex/docker.sock" ]] || fail "Run scripts/toolchain.sh start first."
  mkdir -p "$DOCKER_CONFIG/cli-plugins"
  ln -s "$(command -v docker-compose)" "$DOCKER_CONFIG/cli-plugins/docker-compose"
  forwards=()
  for port in "${ports[@]}"; do
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null; then fail "Port $port is busy."; fi
    forwards+=(-L "127.0.0.1:$port:127.0.0.1:$port")
  done
else
  [[ $(docker context inspect --format '{{.Endpoints.docker.Host}}') == unix://* ]] ||
    fail "Use a local Docker socket."
fi
[[ $(node -v) == "v$(cat .nvmrc)" ]] || fail "Select the Node version in .nvmrc."
java -version 2>&1 | grep -q 'version "21\.' || fail "Select JDK 21."
"${stack[@]}" config --quiet
docker version --format 'Docker engine {{.Server.Version}}'
echo "Starting $project"

mkdir -p "$scratch/api" "$scratch/web" "$scratch/tests"
cp -R api/{src,.mvn,mvnw,pom.xml} "$scratch/api/"
cp package.json package-lock.json tsconfig.json "$scratch/"
cp -R web/{index.html,package.json,public,src,tsconfig.json,vite.config.ts} "$scratch/web/"
cp -R tests/e2e "$scratch/tests/"
(cd "$scratch/api" && ./mvnw -B -ntp -DskipTests package)
(cd "$scratch" && npm ci --prefer-offline --no-audit --no-fund && npm run build)

# Only this user can traverse scratch. Container users can read their own copies.
cfg="$scratch/home/.reservex/db"
mkdir -p "$cfg" "$scratch/bootstrap"
for file in spring.datasource.password spring.flyway.password reservex.tickets.signing-key reservex.demo.password; do
  openssl rand -hex 32 | tr -d '\n' > "$cfg/$file"
done
cp "$cfg/reservex.demo.password" "$scratch/demo.pass"
cp "$cfg/spring.datasource.password" "$scratch/bootstrap/app"
cp "$cfg/spring.flyway.password" "$scratch/bootstrap/migration"
openssl rand -hex 32 > "$scratch/bootstrap/admin"
cp infra/bootstrap.sql "$scratch/bootstrap/"
cp infra/demo/{init.sh,nginx.conf} "$scratch/"
cp "$scratch/api/target/reservex-api-0.0.1-SNAPSHOT.jar" "$scratch/app.jar"
chmod 755 "$scratch/init.sh"
chmod -R a+rX "$scratch/home" "$scratch/bootstrap" "$scratch/web/dist" "$scratch/app.jar" "$scratch/nginx.conf"

# docker cp also works with Colima's host mounts disabled.
container() { "${stack[@]}" ps --all --quiet "$1"; }
created=1
"${stack[@]}" create
pg=$(container postgres)
api=$(container api)
web=$(container web)
docker cp "$scratch/bootstrap" "$pg:/tmp/bootstrap"
docker cp "$scratch/init.sh" "$pg:/docker-entrypoint-initdb.d/10-roles.sh"
docker cp "$scratch/home" "$api:/home/demo"
docker cp "$scratch/app.jar" "$api:/app.jar"
docker cp "$scratch/nginx.conf" "$web:/etc/nginx/conf.d/default.conf"
docker cp "$scratch/web/dist/." "$web:/usr/share/nginx/html/"
if [[ $# == 1 ]]; then
  grafana=$(container grafana)
  openssl rand -hex 24 > "$scratch/grafana.pass"
  cp "$scratch/grafana.pass" "$scratch/admin.pass"
  cp -R infra/monitoring "$scratch/"
  chmod -R a+rX "$scratch/monitoring" "$scratch/admin.pass"
  docker cp "$scratch/monitoring/prometheus.yml" "$(container prometheus):/etc/prometheus/prometheus.yml"
  docker cp "$scratch/admin.pass" "$grafana:/tmp/grafana.pass"
  docker cp "$scratch/monitoring/grafana/." "$grafana:/etc/grafana/"
fi
"${stack[@]}" up -d --no-recreate
if [[ $(uname -s) == Darwin ]]; then
  ssh -NT -F "$LIMA_HOME/colima-reservex/ssh.config" -o BatchMode=yes -o ControlPath=none \
    -o ControlMaster=no -o ExitOnForwardFailure=yes "${forwards[@]}" lima-colima-reservex &
  bridge=$!
fi

ready() {
  for attempt in {1..90}; do
    if [[ -n ${bridge:-} ]]; then kill -0 "$bridge" || fail "Local port forwarding stopped."; fi
    if curl -fs --max-time 3 "$1" | grep -q "$2"; then return; fi
    [[ -z $("${stack[@]}" ps -aq --status exited) ]] || break
    sleep 1
  done
  "${stack[@]}" ps -a
  fail "Demo readiness check failed for $1."
}
ready http://127.0.0.1:4180/ 'id="root"'
ready 'http://127.0.0.1:4180/api/v1/events?city=Delhi' '"items":\[{'
if [[ $# == 1 ]]; then
  ready http://127.0.0.1:3300/api/health '"ok"'
  node tests/demo/monitoring.mjs "$scratch/grafana.pass"
  echo "Grafana http://127.0.0.1:3300/d/reservex-local/  admin password file: $scratch/grafana.pass"
fi
echo "ReserveX http://127.0.0.1:4180/  demo password file: $scratch/demo.pass"
echo "Press Ctrl+C to discard this demo and its data."
while sleep 3; do
  [[ -z ${bridge:-} ]] || kill -0 "$bridge" || fail "Local port forwarding stopped."
  [[ -z $("${stack[@]}" ps -aq --status exited) ]] || fail "A demo container stopped."
done
