# MDMS Ledger

This repo is the version history and audit trail for MDMS-v2 master data on every DIGIT cluster, together with the local tool that maintains it.

- Every schema and record of a cluster is stored here as a JSON file.
- Every change is a Git commit that says **who** made it (GitHub account), **when**, on **which cluster**, and **why**.
- Changes go through the tool, which shows a side-by-side diff against the live server, validates like MDMS does, and refuses to overwrite someone else's newer change.

## What's in the repo

```
mdms-ledger/
├── mdms-leader-code/        the tool (Docker Compose: UI + backend)
└── mdms-leader-data/        the ledger, one folder per cluster
    ├── dev/
    ├── qa/
    ├── uat/
    └── demo/
```

| Folder | Written by | Edit by hand? |
|---|---|---|
| `mdms-leader-code/` | developers | yes, through normal pull requests |
| `mdms-leader-data/<cluster>/` | the tool only (Sync and Publish) | **no**: hand edits are not sent to MDMS, and the next Sync overwrites them |

### Inside a cluster folder

```
mdms-leader-data/dev/
├── schemas/
│   └── dev/                                    state tenant (MDMS keeps schemas there)
│       └── HCM-ADMIN-CONSOLE.schemas.json      one file per schema
└── data/
    ├── dev/                                    one folder per tenant that has its own records
    │   └── HCM-ADMIN-CONSOLE.schemas/          one folder per schemaCode
    │       └── user-microplan-ingestion.json   one file per record (uniqueIdentifier)
    ├── demo/
    └── etpmo/
```

- **Path:** `data/<tenantId>/<schemaCode>/<uniqueIdentifier>.json`.
- **File contents:** the full MDMS row (`id`, `tenantId`, `schemaCode`, `uniqueIdentifier`, `isActive`, `data`, `auditDetails`), with keys sorted so diffs show only real changes.
- **Tenant folders:** a tenant with no records of its own has no folder. At runtime it uses its parent's records through MDMS's tenant fallback.
- **Deactivated records** stay in place with `"isActive": false`. MDMS never deletes records, so neither does the ledger.
- **File names:** characters outside `A–Z a–z 0–9 . - _` are percent-encoded (e.g. `a/b` becomes `a%2Fb`). The real value is always inside the file.

## Reading the history

Each commit touches one cluster folder. The subject says what happened, and the trailers carry the audit fields:

```
update(dev): HCM-ADMIN-CONSOLE.schemas user-microplan-ingestion @ dev

Add FIELD_SUPPORT role to the user template

Ledger-Action: update            (sync | create | update | deactivate | reactivate)
Cluster-Env: dev
Tenant: dev
Schema-Code: HCM-ADMIN-CONSOLE.schemas
Unique-Id: user-microplan-ingestion
Record-Id: 0b6f…
Mdms-Last-Modified: 1793184998803
Published-By: ritikegov
```

- `sync(<cluster>): …` commits record the server's state, including changes made outside the tool (kubectl, other UIs). These carry `Synced-By:`.
- The commit author is the person who published, taken from their own Git identity. There is no shared bot account.

Useful commands:

```bash
git log --oneline -- mdms-leader-data/dev/data/dev/HCM-ADMIN-CONSOLE.schemas/user-microplan-ingestion.json
git log --grep "Published-By: ritikegov" --oneline
git log --grep "Cluster-Env: qa" --since "1 week ago" --oneline
git diff HEAD~5 -- mdms-leader-data/dev/data/dev/HCM.Products/       # what changed in a master
```

The tool's **History** tab shows the same information with a side-by-side compare.

## Getting started

To install every prerequisite in one go (Ubuntu/Debian or macOS), run `bash setup-local.sh`. See [LOCALSETUP.md](LOCALSETUP.md) for the details and the manual steps.

You need:
- Docker;
- an SSH key that GitHub accepts (`ssh -T git@github.com` greets you by name);
- to be added as a **collaborator** on this repo.

No GitHub token is needed.

```bash
cd mdms-leader-code
cp .env.example .env            # set the cluster, MDMS URL and context path, tenant
docker compose up -d --build
# open http://localhost:8085
```

Full setup, usage and the safety guarantees are in [mdms-leader-code/README.md](mdms-leader-code/README.md).

## Rules for this repo

- **Don't edit, move or delete files under `mdms-leader-data/` by hand.** Change data with the tool, so that MDMS and the ledger stay in step.
- **Don't force-push or rewrite history.** The history *is* the audit trail. Protect the branch against force-pushes and deletions, but don't require pull requests on it, because the tool pushes directly.
- **Never commit `.env`.** It holds your MDMS access token, and it is gitignored.
- **One folder per cluster.** A tool running with `CLUSTER_ENV_NAME=qa` only reads and writes `mdms-leader-data/qa/`.
