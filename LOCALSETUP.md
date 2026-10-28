# Local setup

How to get the MDMS Ledger tool running on your laptop, on **Ubuntu / Debian Linux** or **macOS**. On Windows, use WSL2 with Ubuntu and follow the Linux steps.

You can do it in one go with the script (step 1), or by hand (steps 2 to 4). Both end at step 5.

## What you need

| Tool | Why | Needed for |
|---|---|---|
| git | clone the repo, the tool's ledger | running the tool |
| Docker + Compose v2 | runs the tool (UI + backend in one container) | running the tool |
| SSH key added to GitHub | clone the repo; the tool pushes as you | running the tool |
| git `user.name` / `user.email` | author of your ledger commits | running the tool |
| JDK 17, Maven | build and test the backend outside Docker | development only |
| Node.js 20 | build and test the UI outside Docker | development only |

You also need to be a **collaborator** on `github.com/ritikegov/mdms-ledger`, so ask the repo owner to add your GitHub account.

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
- creates an SSH key if you have none;
- adds GitHub's host key after checking it against GitHub's published fingerprint;
- shows you the public key to add on GitHub, and waits until GitHub accepts it;
- clones the repo to `~/mdms-ledger` (unless you run it from inside a clone);
- creates `mdms-leader-code/.env` from the example.

**If you don't have the repo yet,** get just the script from a teammate, or open it on GitHub, choose **Raw** and save it. Then run it: it clones the repo for you once your SSH key works.

After it reports **All set**, continue at [step 5](#5-configure-env).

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

## 3. Git identity

```bash
git config --global user.name  "Your Name"
git config --global user.email "you@example.org"    # the email on your GitHub account
```

## 4. SSH key for GitHub

1. **Do you already have a key?**
   ```bash
   ls ~/.ssh/id_ed25519.pub ~/.ssh/id_rsa.pub 2>/dev/null
   ```
2. **If not, create one.** A passphrase is recommended.
   ```bash
   ssh-keygen -t ed25519 -C "you@example.org"
   ```
3. **Load it into your ssh-agent.** The tool's container uses your agent, so the key must be loaded there.
   ```bash
   # Linux (desktop sessions usually start an agent; otherwise: eval "$(ssh-agent -s)")
   ssh-add ~/.ssh/id_ed25519
   # macOS (also stores the passphrase in Keychain)
   ssh-add --apple-use-keychain ~/.ssh/id_ed25519
   ```
4. **Add the public key to GitHub.** Print it, then paste it at **https://github.com/settings/ssh/new**. The title can be anything, e.g. your laptop's name; the key type is **Authentication Key**.
   ```bash
   cat ~/.ssh/id_ed25519.pub
   ```
5. **Test it.** The answer must greet you by your GitHub username:
   ```bash
   ssh -T git@github.com
   # Hi <your-github-username>! You've successfully authenticated, but GitHub does not provide shell access.
   ```
6. **Clone the repo:**
   ```bash
   git clone git@github.com:ritikegov/mdms-ledger.git ~/mdms-ledger
   ```

## 5. Configure `.env`

```bash
cd ~/mdms-ledger/mdms-leader-code
cp .env.example .env          # if the script did not already do it
```

Edit `.env` for the cluster you work on. Example for dev through a port-forward:

```ini
CLUSTER_ENV_NAME=dev                          # folder under mdms-leader-data/
BASE_URL_MDMS_V2=http://localhost:8080        # or https://<cluster-domain>
MDMS_CONTEXT_PATH=/egov-mdms-service          # differs per cluster
ACCESS_TOKEN=                                 # only for a domain URL; ignored for localhost
MDMS_TENANT_ID=dev                            # state-level tenant
GITHUB_REPO=git@github.com:ritikegov/mdms-ledger.git
GITHUB_BRANCH=main
```

`.env` is gitignored. Never commit it, because it can hold your access token.

## 6. Run it

1. **Reach MDMS.** Either port-forward it:
   ```bash
   kubectl port-forward svc/<mdms-service> 8080:8080 -n <namespace>   # or Shift-F on the pod in k9s
   ```
   or set `BASE_URL_MDMS_V2` to the cluster domain and fill in `ACCESS_TOKEN`.
2. **Start the tool:**
   ```bash
   # Linux
   docker compose up -d --build
   # macOS (Docker Desktop)
   docker compose -f docker-compose.yml -f docker-compose.mac.yml up -d --build
   ```
3. **Open http://localhost:8085.** The header should show:
   - the cluster badge;
   - **MDMS reachable**;
   - **GitHub @your-username**, about 10 seconds after start.
4. **First time on a cluster:** click **Sync from MDMS** to import it.

To stop the tool, run `docker compose down`. Its own copy of the ledger is kept in a Docker volume, so the next start is fast.

## Troubleshooting

| You see | Fix |
|---|---|
| `ssh-agent is not running` when starting Compose | Start an agent and load your key: `eval "$(ssh-agent -s)" && ssh-add`, then start again from the same terminal. |
| **GitHub: no push access** | Check that `ssh -T git@github.com` greets you, that `ssh-add -l` lists your key, and that you are a collaborator on the repo. Then click **Check again**. |
| **MDMS not reachable … Connection refused** | Start the port-forward, and make sure its local port matches `BASE_URL_MDMS_V2`. |
| **MDMS … HTTP 401 / 403** | `ACCESS_TOKEN` has expired. Get a new one, update `.env`, and run `docker compose up -d`. |
| `permission denied … docker.sock` (Linux) | Log out and back in after being added to the `docker` group, or run `newgrp docker`. |
| `git push` rejected (`fetch first`) when pushing code | The tool pushes data commits to `main`. Run `git pull --rebase origin main` before committing code. |
| Port 8085 is busy | Set `LEDGER_PORT=<free port>` in `.env`. |

macOS support (`docker-compose.mac.yml`) has not been tested on a Mac yet. Please report anything that doesn't work.
