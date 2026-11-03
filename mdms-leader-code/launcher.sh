#!/usr/bin/env bash
# Keeps the MDMS Ledger tool on the latest code, so teammates only ever run `docker compose up -d`.
#
#  1. Fetches mdms-leader-code/ from GITHUB_REPO (branch LEDGER_CODE_BRANCH, default GITHUB_BRANCH)
#     with the developer's own SSH agent; only the code folder is downloaded, never the ledger data.
#  2. Builds it (UI + backend) if that exact version was not built before; builds are cached in
#     the ledger-work volume, so a restart without new code starts in seconds.
#  3. Runs it, then checks for new code every LEDGER_UPDATE_INTERVAL seconds. New code is built
#     while the current version keeps serving, and swapped in once no sync is running.
#  4. A version that fails to build or start is skipped and the last good one keeps running.
#     With GitHub unreachable, the last good build (or the one baked into the image) is used.
#
# Set LEDGER_AUTO_UPDATE=false in .env to run the code baked into the image (for local development).
set -uo pipefail

STATE=${LEDGER_LAUNCHER_DIR:-/data/launcher}
CODE_PATH=mdms-leader-code
BRANCH=${LEDGER_CODE_BRANCH:-${GITHUB_BRANCH:-main}}
INTERVAL=${LEDGER_UPDATE_INTERVAL:-300}
[ "$INTERVAL" -ge 60 ] 2>/dev/null || INTERVAL=60
AUTO_UPDATE=${LEDGER_AUTO_UPDATE:-true}
PORT=${SERVER_PORT:-8080}
BUILTIN_JAR=/opt/ledger/app.jar
SRC=$STATE/code
APP_PID=
RUNNING_VERSION=

log() { echo "[launcher] $(date -u +%Y-%m-%dT%H:%M:%SZ) $*"; }

mkdir -p "$STATE/builds" "$STATE/bad"
rm -f "$STATE"/bad/*.pending

# Same SSH settings as the backend (GitConfig.sshCommand): host keys checked against the
# developer's known_hosts, a first-seen host remembered locally.
KNOWN_HOSTS=${LEDGER_KNOWN_HOSTS:-$STATE/known_hosts}
mkdir -p "$(dirname "$KNOWN_HOSTS")"
GIT_SSH_COMMAND="ssh -o BatchMode=yes -o ConnectTimeout=15 -o StrictHostKeyChecking=accept-new -o UserKnownHostsFile=$KNOWN_HOSTS"
if [ -n "${HOST_KNOWN_HOSTS:-}" ] && [ -r "$HOST_KNOWN_HOSTS" ]; then
  GIT_SSH_COMMAND="$GIT_SSH_COMMAND -o GlobalKnownHostsFile=$HOST_KNOWN_HOSTS"
fi
export GIT_SSH_COMMAND GIT_TERMINAL_PROMPT=0

# Seed the dependency caches from the image so the first build does not download everything.
[ -d "$STATE/m2" ] || { [ -d /opt/ledger/m2-seed ] && cp -r /opt/ledger/m2-seed "$STATE/m2"; }
[ -d "$STATE/npm-cache" ] || { [ -d /opt/ledger/npm-seed ] && cp -r /opt/ledger/npm-seed "$STATE/npm-cache"; }

# ---- Fetch and build ------------------------------------------------------------------------

# Updates $SRC to the latest code and prints the tree id of mdms-leader-code/ (the version).
# Data commits do not change this id, so they never trigger a rebuild.
fetch_latest() {
  if [ ! -d "$SRC/.git" ]; then
    rm -rf "$SRC"
    git clone --quiet --depth 1 --filter=blob:none --no-checkout --single-branch --branch "$BRANCH" \
      "$GITHUB_REPO" "$SRC" >&2 || return 1
    git -C "$SRC" sparse-checkout set --cone "$CODE_PATH" >&2 || return 1
  fi
  git -C "$SRC" fetch --quiet --depth 1 --filter=blob:none origin \
    "+refs/heads/$BRANCH:refs/remotes/origin/$BRANCH" >&2 || return 1
  git -C "$SRC" checkout --quiet --force --detach "refs/remotes/origin/$BRANCH" >&2 || return 1
  git -C "$SRC" rev-parse "HEAD:$CODE_PATH"
}

# Builds the checked-out code as version $1 unless already built. Returns non-zero on failure.
build() {
  local version=$1 out=$STATE/builds/$1 work=$STATE/work buildlog=$STATE/build-$1.log
  [ -f "$out/app.jar" ] && return 0
  [ -f "$STATE/bad/$version" ] && return 1
  log "Building new version ${version:0:12} (log: $buildlog)"
  rm -rf "$work" && mkdir -p "$work"
  cp -r "$SRC/$CODE_PATH/." "$work/"
  if ! ( cd "$work/frontend" \
          && npm ci --no-audit --no-fund --prefer-offline --cache "$STATE/npm-cache" \
          && npm run build \
          && mkdir -p ../backend/src/main/resources/static \
          && cp -r dist/. ../backend/src/main/resources/static/ \
          && cd ../backend \
          && mvn -q -B -Dmaven.repo.local="$STATE/m2" -DskipTests package ) >"$buildlog" 2>&1; then
    log "Build of ${version:0:12} FAILED; staying on the current version. Last lines of the log:"
    tail -n 30 "$buildlog" | sed 's/^/    /'
    touch "$STATE/bad/$version"
    rm -rf "$work"
    return 1
  fi
  mkdir -p "$out" && cp "$work/backend/target/mdms-ledger.jar" "$out/app.jar"
  rm -rf "$work"
  log "Built ${version:0:12}"
}

# Drops builds other than the running and the last known good one.
prune_builds() {
  local good
  good=$(cat "$STATE/good" 2>/dev/null || true)
  for dir in "$STATE"/builds/*/; do
    local v
    v=$(basename "$dir")
    [ "$v" = "$RUNNING_VERSION" ] || [ "$v" = "$good" ] || rm -rf "$dir"
  done
  find "$STATE" -maxdepth 1 -name 'build-*.log' -mtime +7 -delete 2>/dev/null || true
}

# ---- Run ------------------------------------------------------------------------------------

jar_for() { [ "$1" = builtin ] && echo "$BUILTIN_JAR" || echo "$STATE/builds/$1/app.jar"; }

start_app() {
  local version=$1
  log "Starting version ${version:0:12}"
  LEDGER_CODE_VERSION=$version java ${JAVA_OPTS:--XX:MaxRAMPercentage=75} \
    -jar "$(jar_for "$version")" &
  APP_PID=$!
  RUNNING_VERSION=$version
}

# Waits until the UI answers; non-zero if the app exits or does not come up in time.
wait_healthy() {
  for _ in $(seq 1 120); do
    kill -0 "$APP_PID" 2>/dev/null || return 1
    curl -fs -o /dev/null "http://127.0.0.1:$PORT/" && return 0
    sleep 2
  done
  return 1
}

stop_app() {
  [ -n "$APP_PID" ] && kill -0 "$APP_PID" 2>/dev/null || return 0
  kill -TERM "$APP_PID"
  for _ in $(seq 1 100); do
    kill -0 "$APP_PID" 2>/dev/null || { wait "$APP_PID" 2>/dev/null; APP_PID=; return 0; }
    sleep 1
  done
  kill -KILL "$APP_PID" 2>/dev/null
  wait "$APP_PID" 2>/dev/null
  APP_PID=
}

sync_running() { curl -fs "http://127.0.0.1:$PORT/api/sync" 2>/dev/null | grep -q '"state":"RUNNING"'; }

# Starts the newest usable version, falling back to the last good build and then the image's own.
start_best() {
  local candidate=$1 good
  good=$(cat "$STATE/good" 2>/dev/null || true)
  for v in "$candidate" "$good" builtin; do
    [ -n "$v" ] && [ -f "$(jar_for "$v")" ] || continue
    [ "$v" != builtin ] && [ -f "$STATE/bad/$v" ] && continue
    start_app "$v"
    if wait_healthy; then
      [ "$v" != builtin ] && echo "$v" > "$STATE/good"
      log "Version ${v:0:12} is up on port $PORT"
      return 0
    fi
    stop_app
    # Only blame the code if an earlier version can still start; otherwise it is the setup (.env).
    if [ "$v" != builtin ]; then
      log "Version ${v:0:12} did not start; trying the previous one"
      touch "$STATE/bad/$v.pending"
    fi
  done
  return 1
}

trap 'log "Stopping"; stop_app; exit 0' TERM INT

# Hands over to the launcher.sh shipped with the latest code, so changes to this script reach
# everyone without rebuilding the image. Copied first: bash reads a script while running it.
maybe_handover() {
  local fetched=$SRC/$CODE_PATH/launcher.sh
  [ -f "$fetched" ] || return 0
  cmp -s "$fetched" "$0" && return 0
  cp "$fetched" "$STATE/launcher.next.sh" && mv "$STATE/launcher.next.sh" "$STATE/launcher.sh"
  log "Launcher changed; switching to the new one"
  stop_app
  exec bash "$STATE/launcher.sh"
}

# ---- Main -----------------------------------------------------------------------------------

latest=builtin
if [ "$AUTO_UPDATE" = true ]; then
  if v=$(fetch_latest); then
    maybe_handover
    build "$v" && latest=$v
  else
    log "Could not fetch the latest code from $GITHUB_REPO; using the last version built here"
    latest=$(cat "$STATE/good" 2>/dev/null || echo builtin)
  fi
else
  log "LEDGER_AUTO_UPDATE=$AUTO_UPDATE: running the code baked into the image"
fi

if ! start_best "$latest"; then
  log "The tool could not start. Check the errors above (often a value in .env)."
  exit 1
fi
# A fallback started, so the versions that failed before it are broken: never try them again.
for p in "$STATE"/bad/*.pending; do [ -e "$p" ] && mv "$p" "${p%.pending}"; done
prune_builds

while true; do
  # Sleep in short steps so a dying app or a `docker compose down` is noticed promptly.
  for _ in $(seq 1 $((INTERVAL / 5))); do
    sleep 5 & wait $!
    if ! kill -0 "$APP_PID" 2>/dev/null; then
      wait "$APP_PID"; code=$?
      log "The tool exited (code $code); restarting the container"
      [ "$code" -eq 0 ] && code=1   # non-zero so Docker's restart policy brings it back
      exit "$code"
    fi
  done
  [ "$AUTO_UPDATE" = true ] || continue

  v=$(fetch_latest) || { log "Update check failed (GitHub unreachable?); will retry"; continue; }
  [ "$v" = "$RUNNING_VERSION" ] && continue
  build "$v" || continue

  while sync_running; do
    log "New version ready; waiting for the running sync to finish"
    sleep 15 & wait $!
  done
  maybe_handover
  previous=$RUNNING_VERSION
  log "Switching ${previous:0:12} -> ${v:0:12}"
  stop_app
  start_app "$v"
  if wait_healthy; then
    echo "$v" > "$STATE/good"
    log "Version ${v:0:12} is up"
    prune_builds
  else
    log "Version ${v:0:12} did not start; going back to ${previous:0:12}"
    stop_app
    touch "$STATE/bad/$v"
    start_best "$previous" || { log "Could not restart the previous version"; exit 1; }
  fi
done
