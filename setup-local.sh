#!/usr/bin/env bash
# Local setup for the MDMS Ledger tool.
#
# Checks every prerequisite and installs only what is missing:
#   required:   git, Docker + Compose v2, an SSH key GitHub accepts, git user.name/email
#   dev tools:  JDK 17, Maven, Node.js 20   (only needed to build/test outside Docker)
#
# Supported: Ubuntu / Debian (apt) and macOS (Homebrew). Safe to run again at any time.
#
#   bash setup-local.sh                  # check + install everything missing
#   bash setup-local.sh --check          # only report, change nothing
#   bash setup-local.sh --skip-dev-tools # skip JDK / Maven / Node
#
# Written for bash 3.2 (the macOS default): no associative arrays or ${var,,}.

set -euo pipefail

REPO_SSH_URL="git@github.com:ritikegov/mdms-ledger.git"
CLONE_DIR="${HOME}/mdms-ledger"
JAVA_MIN=17
NODE_MIN=20
# GitHub's published ED25519 host key fingerprint (docs.github.com: "GitHub's SSH key fingerprints").
GITHUB_ED25519_FP="SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU"

CHECK_ONLY=false
DEV_TOOLS=true
for arg in "$@"; do
  case "$arg" in
    --check) CHECK_ONLY=true ;;
    --skip-dev-tools) DEV_TOOLS=false ;;
    -h|--help) sed -n '2,15p' "$0"; exit 0 ;;
    *) echo "Unknown option: $arg (see --help)"; exit 2 ;;
  esac
done

# ---------------------------------------------------------------- output helpers
if [ -t 1 ]; then G=$'\033[32m'; Y=$'\033[33m'; R=$'\033[31m'; B=$'\033[1m'; N=$'\033[0m'; else G=""; Y=""; R=""; B=""; N=""; fi
ok()   { printf '  %s✔%s %s\n' "$G" "$N" "$1"; }
miss() { printf '  %s✘%s %s\n' "$R" "$N" "$1"; }
warn() { printf '  %s!%s %s\n' "$Y" "$N" "$1"; }
step() { printf '\n%s%s%s\n' "$B" "$1" "$N"; }
die()  { printf '%sError:%s %s\n' "$R" "$N" "$1" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }
MISSING=0
need() { MISSING=$((MISSING + 1)); }

# ---------------------------------------------------------------- platform
OS="$(uname -s)"
case "$OS" in
  Darwin) PLATFORM=mac ;;
  Linux)
    if have apt-get; then PLATFORM=debian
    else die "This script supports Ubuntu/Debian (apt) and macOS. On other Linux distributions, install the tools in LOCALSETUP.md by hand."; fi ;;
  *) die "Unsupported OS: $OS. Use Ubuntu/Debian or macOS (on Windows, use WSL2 with Ubuntu)." ;;
esac

if [ "$(id -u)" -eq 0 ]; then SUDO=""; else SUDO="sudo"; fi

APT_UPDATED=false
apt_install() {
  if [ "$APT_UPDATED" = false ]; then $SUDO apt-get update -qq; APT_UPDATED=true; fi
  $SUDO env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq "$@" >/dev/null
}

ensure_brew() {
  if have brew; then return; fi
  [ -x /opt/homebrew/bin/brew ] && eval "$(/opt/homebrew/bin/brew shellenv)" && return
  [ -x /usr/local/bin/brew ] && eval "$(/usr/local/bin/brew shellenv)" && return
  step "Installing Homebrew (macOS package manager)"
  /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"
  if [ -x /opt/homebrew/bin/brew ]; then eval "$(/opt/homebrew/bin/brew shellenv)"; else eval "$(/usr/local/bin/brew shellenv)"; fi
}

# Major version of a tool, e.g. "17" from `java -version`.
major_of() { echo "$1" | grep -Eo '[0-9]+(\.[0-9]+)*' | head -1 | cut -d. -f1; }

echo "${B}MDMS Ledger - local setup${N} ($PLATFORM$([ "$CHECK_ONLY" = true ] && echo ', check only'))"

# ---------------------------------------------------------------- base tools
step "1. Base tools"
for tool in curl git; do
  if have "$tool"; then ok "$tool $($tool --version 2>&1 | head -1 | grep -Eo '[0-9]+\.[0-9]+(\.[0-9]+)?' | head -1)"
  elif [ "$CHECK_ONLY" = true ]; then miss "$tool not installed"; need
  else
    echo "  installing $tool..."
    if [ "$PLATFORM" = mac ]; then
      if [ "$tool" = git ]; then xcode-select --install 2>/dev/null || true; ensure_brew; brew install git; else ensure_brew; brew install curl; fi
    else apt_install "$tool" ca-certificates; fi
    ok "$tool installed"
  fi
done

# ---------------------------------------------------------------- docker
step "2. Docker + Compose v2"
install_docker_debian() {
  # Docker's official apt repository (docs.docker.com/engine/install/ubuntu).
  . /etc/os-release
  local distro="$ID"; [ "$distro" = ubuntu ] || [ "$distro" = debian ] || distro="${ID_LIKE%% *}"
  apt_install ca-certificates curl gnupg
  $SUDO install -m 0755 -d /etc/apt/keyrings
  curl -fsSL "https://download.docker.com/linux/${distro}/gpg" | $SUDO gpg --dearmor --yes -o /etc/apt/keyrings/docker.gpg
  $SUDO chmod a+r /etc/apt/keyrings/docker.gpg
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.gpg] https://download.docker.com/linux/${distro} ${VERSION_CODENAME} stable" \
    | $SUDO tee /etc/apt/sources.list.d/docker.list >/dev/null
  APT_UPDATED=false
  apt_install docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
  if [ -n "$SUDO" ]; then
    $SUDO usermod -aG docker "$USER"
    warn "Added $USER to the 'docker' group: log out and back in (or run 'newgrp docker') before using docker without sudo."
  fi
  $SUDO systemctl enable --now docker >/dev/null 2>&1 || warn "Could not start the Docker service automatically; start it with: sudo systemctl start docker"
}

if have docker; then
  ok "docker $(docker --version | grep -Eo '[0-9]+\.[0-9]+\.[0-9]+' | head -1)"
  if docker compose version >/dev/null 2>&1; then ok "docker compose $(docker compose version --short 2>/dev/null)"
  elif [ "$CHECK_ONLY" = true ]; then miss "docker compose v2 plugin missing"; need
  elif [ "$PLATFORM" = debian ]; then apt_install docker-compose-plugin || install_docker_debian; ok "docker compose installed"
  else warn "Update Docker Desktop: it includes Compose v2"; fi
  if ! docker info >/dev/null 2>&1; then
    if [ "$PLATFORM" = mac ]; then warn "Docker is installed but not running: open Docker Desktop (open -a Docker)."
    else warn "Docker is installed but not reachable: start it (sudo systemctl start docker) or log in again if you were just added to the docker group."; fi
  fi
elif [ "$CHECK_ONLY" = true ]; then miss "docker not installed"; need
else
  echo "  installing Docker..."
  if [ "$PLATFORM" = mac ]; then
    ensure_brew; brew install --cask docker
    warn "Docker Desktop installed: open it once (open -a Docker) and accept the terms, then re-run this script."
  else install_docker_debian; fi
  ok "Docker installed"
fi

# ---------------------------------------------------------------- dev tools
step "3. Developer tools (only needed to build/test outside Docker)"
if [ "$DEV_TOOLS" = false ]; then
  echo "  skipped (--skip-dev-tools)"
else
  # JDK 17+
  JAVA_V=""; have java && JAVA_V="$(major_of "$(java -version 2>&1 | head -1 | sed 's/.*version "//')")"
  if [ -n "$JAVA_V" ] && [ "$JAVA_V" -ge "$JAVA_MIN" ]; then ok "java $JAVA_V"
  elif [ "$CHECK_ONLY" = true ]; then miss "JDK ${JAVA_MIN}+ not installed${JAVA_V:+ (found $JAVA_V)}"; need
  else
    echo "  installing JDK $JAVA_MIN..."
    if [ "$PLATFORM" = mac ]; then
      ensure_brew; brew install openjdk@17
      $SUDO ln -sfn "$(brew --prefix)/opt/openjdk@17/libexec/openjdk.jdk" /Library/Java/JavaVirtualMachines/openjdk-17.jdk
    else apt_install openjdk-17-jdk; fi
    ok "JDK $JAVA_MIN installed"
  fi

  # Maven
  if have mvn; then ok "maven $(mvn -v 2>/dev/null | head -1 | grep -Eo '[0-9]+\.[0-9]+\.[0-9]+' | head -1)"
  elif [ "$CHECK_ONLY" = true ]; then miss "maven not installed"; need
  else
    echo "  installing Maven..."
    if [ "$PLATFORM" = mac ]; then ensure_brew; brew install maven; else apt_install maven; fi
    ok "maven installed"
  fi

  # Node.js 20+
  NODE_V=""; have node && NODE_V="$(major_of "$(node -v)")"
  if [ -n "$NODE_V" ] && [ "$NODE_V" -ge "$NODE_MIN" ]; then ok "node $(node -v) / npm $(npm -v 2>/dev/null)"
  elif [ "$CHECK_ONLY" = true ]; then miss "Node.js ${NODE_MIN}+ not installed${NODE_V:+ (found $NODE_V)}"; need
  else
    echo "  installing Node.js $NODE_MIN..."
    if [ "$PLATFORM" = mac ]; then
      ensure_brew; brew install node@20; brew link --overwrite --force node@20
    else
      # NodeSource apt repository for Node 20 (the distro package is often older).
      apt_install ca-certificates curl gnupg
      $SUDO install -m 0755 -d /etc/apt/keyrings
      curl -fsSL https://deb.nodesource.com/gpgkey/nodesource-repo.gpg.key | $SUDO gpg --dearmor --yes -o /etc/apt/keyrings/nodesource.gpg
      echo "deb [signed-by=/etc/apt/keyrings/nodesource.gpg] https://deb.nodesource.com/node_20.x nodistro main" \
        | $SUDO tee /etc/apt/sources.list.d/nodesource.list >/dev/null
      APT_UPDATED=false
      apt_install nodejs
    fi
    ok "node $(node -v 2>/dev/null) installed"
  fi
fi

# ---------------------------------------------------------------- git identity
step "4. Git identity (used as the commit author for your changes)"
GIT_NAME="$(git config --global user.name 2>/dev/null || true)"
GIT_EMAIL="$(git config --global user.email 2>/dev/null || true)"
if [ -n "$GIT_NAME" ] && [ -n "$GIT_EMAIL" ]; then ok "user.name / user.email set ($GIT_NAME)"
elif [ "$CHECK_ONLY" = true ]; then miss "git user.name / user.email not set"; need
else
  [ -n "$GIT_NAME" ] || { printf '  Your full name: '; read -r GIT_NAME; git config --global user.name "$GIT_NAME"; }
  [ -n "$GIT_EMAIL" ] || { printf '  Your email (the one on your GitHub account): '; read -r GIT_EMAIL; git config --global user.email "$GIT_EMAIL"; }
  ok "git identity set"
fi

# ---------------------------------------------------------------- ssh key
step "5. SSH key for GitHub"
mkdir -p "$HOME/.ssh" && chmod 700 "$HOME/.ssh"
KEY="$HOME/.ssh/id_ed25519"
if [ -f "$KEY" ]; then ok "key exists: $KEY"
elif [ -f "$HOME/.ssh/id_rsa" ]; then KEY="$HOME/.ssh/id_rsa"; ok "key exists: $KEY"
elif [ "$CHECK_ONLY" = true ]; then miss "no SSH key in ~/.ssh"; need
else
  echo "  creating an ed25519 key (you may set a passphrase, recommended)..."
  ssh-keygen -t ed25519 -C "${GIT_EMAIL:-$(git config --global user.email 2>/dev/null || echo mdms-ledger)}" -f "$KEY"
  ok "key created: $KEY"
fi

# GitHub host key, checked against GitHub's published fingerprint (not blindly trusted).
touch "$HOME/.ssh/known_hosts"
if ssh-keygen -F github.com -f "$HOME/.ssh/known_hosts" >/dev/null 2>&1; then ok "github.com is in known_hosts"
elif [ "$CHECK_ONLY" = true ]; then miss "github.com host key not in known_hosts"; need
else
  scanned="$(ssh-keyscan -t ed25519 github.com 2>/dev/null)"
  fp="$(echo "$scanned" | ssh-keygen -lf - 2>/dev/null | awk '{print $2}')"
  if [ "$fp" = "$GITHUB_ED25519_FP" ]; then echo "$scanned" >> "$HOME/.ssh/known_hosts"; ok "github.com host key verified and added"
  else die "github.com host key fingerprint '$fp' does not match GitHub's published $GITHUB_ED25519_FP - not adding it."; fi
fi

# Agent: the tool's container uses your ssh-agent, so the key must be loaded in it.
if [ -f "$KEY" ]; then
  # ssh-add -l exits 0 = keys loaded, 1 = agent running but empty, 2 = no agent reachable.
  agent_rc=0; ssh-add -l >/dev/null 2>&1 || agent_rc=$?
  if [ "$agent_rc" -eq 2 ]; then
    warn "No ssh-agent in this shell. Desktop sessions (Ubuntu, macOS) start one at login; otherwise run: eval \"\$(ssh-agent -s)\" and re-run."
    need
  elif ssh-add -l 2>/dev/null | grep -q "$(ssh-keygen -lf "$KEY.pub" | awk '{print $2}')"; then ok "key loaded in ssh-agent"
  elif [ "$CHECK_ONLY" = true ]; then miss "key not loaded in ssh-agent (ssh-add)"; need
  else
    if [ "$PLATFORM" = mac ]; then ssh-add --apple-use-keychain "$KEY" 2>/dev/null || ssh-add "$KEY"; else ssh-add "$KEY"; fi
    ok "key added to ssh-agent"
  fi
fi

# Does GitHub accept the key?
GH_GREETING="$(ssh -T -o BatchMode=yes -o ConnectTimeout=10 git@github.com 2>&1 || true)"
GH_LOGIN="$(echo "$GH_GREETING" | sed -n 's/^Hi \([A-Za-z0-9-]*\)!.*/\1/p')"
if [ -n "$GH_LOGIN" ]; then ok "GitHub accepts your key: @$GH_LOGIN"
elif [ "$CHECK_ONLY" = true ]; then miss "GitHub does not accept your key yet"; need
elif [ -f "$KEY.pub" ]; then
  echo
  echo "  Add this public key to GitHub: ${B}https://github.com/settings/ssh/new${N}"
  echo "  (Title: anything, e.g. your laptop name. Key type: Authentication Key.)"
  echo
  cat "$KEY.pub"
  echo
  printf '  Press Enter once you have added it... '; read -r _ || true
  GH_GREETING="$(ssh -T -o BatchMode=yes -o ConnectTimeout=10 git@github.com 2>&1 || true)"
  GH_LOGIN="$(echo "$GH_GREETING" | sed -n 's/^Hi \([A-Za-z0-9-]*\)!.*/\1/p')"
  if [ -n "$GH_LOGIN" ]; then ok "GitHub accepts your key: @$GH_LOGIN"; else miss "GitHub still rejects the key: $GH_GREETING"; need; fi
fi

# ---------------------------------------------------------------- repo
step "6. The repo"
REPO_DIR=""
here="$(cd "$(dirname "$0")" && pwd)"
if [ -d "$here/mdms-leader-code" ] && git -C "$here" rev-parse >/dev/null 2>&1; then REPO_DIR="$here"
elif [ -d "$CLONE_DIR/mdms-leader-code" ]; then REPO_DIR="$CLONE_DIR"; fi

if [ -n "$REPO_DIR" ]; then ok "repo at $REPO_DIR"
elif [ "$CHECK_ONLY" = true ]; then miss "repo not cloned ($REPO_SSH_URL)"; need
elif [ -n "$GH_LOGIN" ]; then
  if git ls-remote "$REPO_SSH_URL" >/dev/null 2>&1; then
    git clone "$REPO_SSH_URL" "$CLONE_DIR" && REPO_DIR="$CLONE_DIR" && ok "cloned into $CLONE_DIR"
  else miss "@$GH_LOGIN has no access to $REPO_SSH_URL - ask the repo owner to add you as a collaborator, then re-run."; need; fi
else warn "Skipping clone until GitHub accepts your SSH key."; fi

if [ -n "$REPO_DIR" ]; then
  ENV_FILE="$REPO_DIR/mdms-leader-code/.env"
  if [ -f "$ENV_FILE" ]; then ok ".env exists (mdms-leader-code/.env)"
  elif [ "$CHECK_ONLY" = true ]; then miss ".env not created yet"; need
  else cp "$REPO_DIR/mdms-leader-code/.env.example" "$ENV_FILE"; ok "created mdms-leader-code/.env from .env.example - edit it for your cluster"; fi
fi

# ---------------------------------------------------------------- summary
step "Summary"
if [ "$MISSING" -gt 0 ]; then
  printf '  %s%d item(s) still need attention%s (see ✘ above).%s\n' "$R" "$MISSING" "$N" "$([ "$CHECK_ONLY" = true ] && echo ' Run without --check to install them.')"
  exit 1
fi
echo "  ${G}All set.${N} Next:"
echo "    1. Edit ${REPO_DIR:-<repo>}/mdms-leader-code/.env (cluster name, MDMS URL, context path, tenant)."
echo "    2. Port-forward MDMS (kubectl/k9s) or use the cluster URL + ACCESS_TOKEN."
if [ "$PLATFORM" = mac ]; then
  echo "    3. cd ${REPO_DIR:-<repo>}/mdms-leader-code && docker compose -f docker-compose.yml -f docker-compose.mac.yml up -d --build"
else
  echo "    3. cd ${REPO_DIR:-<repo>}/mdms-leader-code && docker compose up -d --build"
fi
echo "    4. Open http://localhost:8085"
