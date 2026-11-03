# MDMS Ledger

A local tool for changing MDMS-v2 master data safely. You get:
- a VS Code-style side-by-side diff;
- validation that matches what MDMS will accept;
- protection against overwriting someone else's change;
- a full history in Git that shows who changed what, when and why.

Every developer runs it on their own machine with Docker Compose. Nothing is deployed.

```
mdms-ledger/                    (this repo)
├── mdms-leader-code/           the tool (you are here)
└── mdms-leader-data/
    ├── dev/  qa/  uat/  demo/  one folder per cluster
    │   ├── schemas/{tenantId}/{schemaCode}.json
    │   └── data/{tenantId}/{schemaCode}/{uniqueIdentifier}.json
```

File names are made safe for Linux, macOS and Windows. MDMS treats case as significant, but macOS and Windows do not, so a name with a capital letter ends in a short hash of the exact value, e.g. `HCM-ADMIN-CONSOLE.baseTimeOut~a78e7864/`. This means `baseTimeout` and `baseTimeOut` never share a file. All-lowercase names stay as they are. The real values are always inside the file.

**Cloning on Windows:** some paths are longer than 200 characters, so turn on long paths first:
```bash
git clone -c core.longpaths=true git@github.com:<owner>/mdms-ledger.git
```

## Prerequisites

- Docker with Compose v2.
- Your GitHub account is a **collaborator** on the ledger repo.
- Your SSH key is loaded in an agent. Both of these must work:
  ```bash
  ssh-add -l                    # lists your key
  ssh -T git@github.com         # "Hi <your-github-id>! ..."
  ```
- `~/.gitconfig` has `user.name` and `user.email`. These become the commit author.

The tool never asks for a GitHub token. It uses your SSH agent, and your private key never enters the container.

## Setup

```bash
cd mdms-leader-code
cp .env.example .env            # then edit .env
docker compose up -d --build
```

Then open **http://localhost:8085**.

| `.env` variable | Meaning |
|---|---|
| `CLUSTER_ENV_NAME` | `dev`, `qa`, `uat`, `demo`... This is the folder under `mdms-leader-data/` that is read and written. It also sets the colour of the band at the top of the page. |
| `BASE_URL_MDMS_V2` | `https://<cluster-domain>`, or `http://localhost:<port>` when using a port-forward. |
| `MDMS_CONTEXT_PATH` | The MDMS-v2 context path on that cluster, e.g. `/egov-mdms-service` or `/mdms-v2`. |
| `ACCESS_TOKEN` | DIGIT access token. Used only when the base URL is a domain. |
| `MDMS_TENANT_ID` | The state-level tenant (e.g. `dev`, `pb`). City tenants come from the `tenant.tenants` master. |
| `GITHUB_REPO` / `GITHUB_BRANCH` | The ledger repo as an SSH URL, and the branch to commit to. |

**Port-forward mode:** forward MDMS the way you normally do (default settings are fine), then set `BASE_URL_MDMS_V2=http://localhost:8080` in `.env`.
```bash
kubectl port-forward svc/<mdms-service> 8080:8080 -n <namespace>     # or Shift-F on the pod in k9s
```
On Linux the container uses host networking, so `localhost` inside it is your machine and it reaches the port-forward directly. The tool itself listens on `127.0.0.1:8085` only.

**macOS (Docker Desktop):** host networking does not reach the Mac, so start the tool with the bridge override instead (not yet tested on a Mac):
```bash
docker compose -f docker-compose.yml -f docker-compose.mac.yml up -d --build
```

**To switch cluster:** edit the cluster lines in `.env`, then run `docker compose up -d`.

## Using it

1. **Sync from MDMS** (top right). This pulls every schema and every record, for all tenants, into `mdms-leader-data/<cluster>/` and commits what changed. The first sync is the initial import. Later syncs also record changes made outside the tool.
2. **Pick a schema and a record** on the left.
   - **Edit:** the left side is the record on the server, read-only. The right side is your version and is the only side you can edit. Paste JSON or edit it. If you paste a full MDMS record, the tool offers to keep only its `data`.
   - **Previous / Next** step through the changes. **Copy left to right** takes the server's version of the current change into yours.
   - **Beautify** (Shift+Alt+F) re-indents your version in the same style as the server side, so the diff shows only real changes. For invalid JSON it changes nothing and says which line and column to fix.
   - Opening another record loads it into both sides. If you have unpublished edits, the tool asks before discarding them, and so does closing the browser tab. Your edits survive switching to History and back.
3. **Validate** first re-reads the record from MDMS, so the left side and the diff show the real server version right now. If someone changed it since you opened it, their version appears on the left with the conflict summary. Validate then runs the checks MDMS runs:
   - the JSON schema, including required fields and types;
   - the `x-unique` fields;
   - `x-ref-schema` references, with tenant fallback;
   - unique fields cannot change on update.

   Problems are listed under the editor. The editor itself only flags JSON syntax errors while you type.
4. **Publish changes** asks for a short note on what changed and why, which is saved in the commit, and then:
   1. locks the record for everyone;
   2. checks nobody changed it since you loaded it;
   3. sends it to MDMS and waits until it is really saved;
   4. commits it to the ledger as you.
5. **History** lists every version: who changed it (GitHub login), when, and their note. You can compare any two versions, or the server copy, and **Edit from the right version** to restore an older one.

Schema definitions are synced into the ledger (`schemas/`) for the record, and used by **New** to pre-fill required fields. They are not edited here, because MDMS has no schema update API.

Other buttons:

| Button | What it does | Changes MDMS / ledger? |
|---|---|---|
| **New** | Starts a record with the schema's required fields filled in as empty values. **Create on <cluster>** publishes it. | Yes |
| **Deactivate** | Sets `isActive: false` after the same safety checks and a confirmation. The record stays in MDMS, in the list and in the history. Opening it shows **Inactive**, and the button becomes **Reactivate**. | Yes |
| **Reactivate** | Sets `isActive: true` again. | Yes |
| **Discard and reload** | Throws away your unpublished edits and reloads both sides from the server. It does not ask first. | No |

MDMS never deletes records, so nothing ever leaves the history.

## What keeps updates safe

| Situation | What happens |
|---|---|
| Someone published the record after you loaded it | Publishing is refused, nothing is written, and their version replaces the left side. A summary lists fields **both** of you changed, fields only they changed, and fields only you changed. **Merge non-conflicting fields** applies your changes on top of theirs, and you decide the rest. |
| Two people publish the same record at the same moment | A lock on the shared GitHub repo (`refs/ledger/locks/...`) lets only one through; the other sees "Being edited by @user". A lock older than 5 minutes (e.g. a crashed laptop) is taken over. |
| MDMS accepted the change but has not saved it | MDMS saves asynchronously (Kafka, then the persister). The tool waits up to 30 s for the row to appear. If it doesn't, the result is **unconfirmed** and nothing is committed; reload later and run Sync. |
| MDMS saved it but the push to GitHub failed | MDMS is never rolled back. The commit is queued under your name and retried every minute, and the header shows how many are waiting. |
| GitHub unreachable before you publish | Publishing is refused, because there is no lock without GitHub. MDMS is not touched. |
| Creating a record whose unique identifier exists (even inactive) | Refused with "update it" or "reactivate it". MDMS's own check ignores inactive rows, and the database would reject the duplicate silently. |
| Someone changed MDMS directly (kubectl, another UI) | The record shows **Server differs from ledger** and a **Sync &lt;schema&gt; from MDMS** button. It records the server's current state of that one schema (definition and records at every tenant) in seconds, with MDMS's `lastModifiedBy`; nothing else is touched. Your unpublished edits stay on the right; if the server changed after you started, the conflict summary shows what differs. The full Sync also records it. |

## Audit trail

Each publish is one commit, authored by you (from `~/.gitconfig`), with trailers:
```
update(dev): HCM-PROJECT-TYPES.projectTypes CO-DELIVERY @ dev

Raise minimum age to 6 months

Ledger-Action: update
Cluster-Env: dev
Tenant: dev
Schema-Code: HCM-PROJECT-TYPES.projectTypes
Unique-Id: CO-DELIVERY
Record-Id: 75361fb6-...
Mdms-Last-Modified: 1789711825789
Published-By: <github-login>
```
On a port-forward, MDMS also records `lastModifiedBy: github:<login>`. Through the gateway it records the token's user.

## Known limits

- Changes made directly in MDMS show up in the history when you sync, attributed to MDMS's `lastModifiedBy`, not to a GitHub user.
- The editor runs in the browser. Integers beyond 2^53 lose precision on screen, so check such values before publishing. Decimals like `0.10` are sent exactly as typed.
- Branch protection that *requires pull requests* on `GITHUB_BRANCH` blocks the tool's pushes. Blocking force-pushes and deletions is fine.

## Development

```bash
cd backend  && mvn test          # unit tests + git integration tests against a local bare repo
cd frontend && npm install && npm test && npm run dev   # UI on :5173, API proxied to :8085
```
