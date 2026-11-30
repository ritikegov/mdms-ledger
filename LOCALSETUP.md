# Local setup

How to get the MDMS Ledger tool running on your laptop, on **Ubuntu / Debian Linux** or **macOS**. On Windows, use WSL2 with Ubuntu and follow the Linux steps.

You can do it in one go with the script (step 1), or by hand (step 2). Both end at step 3.

## What you need

| Tool | Why | Needed for |
|---|---|---|
| git | clone and update the repo | running the tool |
| Docker + Compose v2 | runs the tool (UI + backend in one container) | running the tool |
| DIGIT employee account | you log in to the tool with it; your changes are recorded under it | running the tool |
| JDK 17, Maven | build and test the backend outside Docker | development only |
| Node.js 20 | build and test the UI outside Docker | development only |

## 1. Quick way: the setup script

`setup-local.sh` checks each item above and installs only what is missing:
- **Linux:** uses apt, plus Docker's and NodeSource's official repositories.
- **macOS:** uses Homebrew, and installs Homebrew itself if needed.

It is safe to run again at any time.

```bash
bash setup-local.sh                    # check and install what is missing
bash setup-local.sh --check            # only report, change nothing
bash setup-local.sh --skip-dev-tools   # skip JDK / Maven / Node
```

It also:
- clones the repo over HTTPS to `~/mdms-ledger` (unless you run it from inside a clone);
- creates `mdms-leader-code/.env` from the example.

**If you don't have the repo yet,** clone it first (`git clone https://github.com/ritikegov/mdms-ledger.git ~/mdms-ledger`) and run the script from there.

After it reports **All set**, continue at [step 3](#3-configure-env).

**After the script, on Linux:** if Docker was just installed, log out and back in (or run `newgrp docker`) so you can use `docker` without `sudo`.

**After the script, on macOS:** open **Docker Desktop** once (`open -a Docker`) and accept its terms before the first run.

## 2. Install the tools by hand

**Ubuntu / Debian**
```bash
sudo apt-get update
sudo apt-get install -y git curl ca-certificates gnupg

# Docker Engine + Compose v2 (official repo: https://docs.docker.com/engine/install/ubuntu/)
sudo install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg | sudo gpg --dearmor -o /etc/apt/keyrings/docker.gpg
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.gpg] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo $VERSION_CODENAME) stable" \
  | sudo tee /etc/apt/sources.list.d/docker.list
sudo apt-get update && sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker "$USER"        # then log out and back in

# Development only
sudo apt-get install -y openjdk-17-jdk maven
curl -fsSL https://deb.nodesource.com/setup_20.x | sudo -E bash - && sudo apt-get install -y nodejs
```
On Debian, replace `ubuntu` with `debian` in the two Docker URLs.

**macOS**
```bash
/bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"   # if you have no Homebrew
brew install git
brew install --cask docker            # then open Docker Desktop once
brew install openjdk@17 maven node@20 # development only
```

**Check:**
```bash
git --version; docker --version; docker compose version
java -version; mvn -v; node -v        # development only
```

**Clone the repo:**
```bash
git clone https://github.com/ritikegov/mdms-ledger.git ~/mdms-ledger
```

## 3. Configure `.env`

```bash
cd ~/mdms-ledger/mdms-leader-code
cp .env.example .env          # if the script did not already do it
```

Edit `.env` for the cluster you work on. Example for dev:

```ini
BASE_URL=https://unified-dev.digit.org        # the cluster's domain
MDMS_CONTEXT_PATH=/mdms-v2                    # differs per cluster
MDMS_TENANT_ID=dev                            # state-level tenant you log in to

# Optional: publish through a kubectl port-forward to mdms-v2 (see the README)
KUBE_CONTEXT=unified-dev-read                 # from `kubectl config get-contexts`
MDMS_NAMESPACE=egov                           # namespace of the mdms-v2 service
```

`.env` is gitignored. Never commit it.

## 4. Run it

1. **Start the tool:**
   ```bash
   # Linux
   docker compose up -d --build
   # macOS (Docker Desktop)
   docker compose -f docker-compose.yml -f docker-compose.mac.yml up -d --build
   ```
2. **Open http://localhost:8085** and log in with your own DIGIT employee username and password. The header then shows:
   - the cluster badge;
   - **MDMS reachable**;
   - **Logged in as** your name.

To stop the tool, run `docker compose down`. To update it, run `git pull`, then `docker compose up -d --build`.

## Troubleshooting

| You see | Fix |
|---|---|
| **DIGIT did not accept this username and password** | Check them, and that your account belongs to the tenant in `MDMS_TENANT_ID`. |
| **Your DIGIT role is not allowed to do this** | Your roles lack that action (e.g. `_update/<schemaCode>` or audit search). Ask a DIGIT admin to grant it. |
| **MDMS not reachable** | Check `BASE_URL` and `MDMS_CONTEXT_PATH` in `.env`, and that the cluster is up. |
| `permission denied … docker.sock` (Linux) | Log out and back in after being added to the `docker` group, or run `newgrp docker`. |
| History tab: **History is not available** | The cluster has no audit-service at `AUDIT_CONTEXT_PATH` (default `/audit-service`), your role may not call `/log/v1/_search`, or audit-service is not recording MDMS changes. Editing and publishing still work. |
| Port 8085 is busy | Set `LEDGER_PORT=<free port>` in `.env`. |
| **Writes port-forward down**: `stat /tmp/kube/config: no such file` | The tool reads `~/.kube/config`. Make sure your kubeconfig is there, then `docker compose up -d`. |
| **Writes port-forward down**: `context ... does not exist` or `forbidden` | Check `KUBE_CONTEXT` with `kubectl config get-contexts`, and that it may port-forward in `MDMS_NAMESPACE`. |
| **not the MDMS behind ...** when publishing | `KUBE_CONTEXT` or `MDMS_NAMESPACE` points at another cluster or namespace. Nothing was written. |

macOS support (`docker-compose.mac.yml`) has not been tested on a Mac yet. Please report anything that doesn't work.
