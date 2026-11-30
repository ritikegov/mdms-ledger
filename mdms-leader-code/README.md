# MDMS Ledger

A local tool for changing MDMS-v2 master data safely. You get:
- a VS Code-style side-by-side diff;
- validation that matches what MDMS will accept;
- protection against overwriting someone else's change;
- the full version history of every record, read from audit-service: who changed what, and when.

You log in with your own DIGIT employee account. The tool keeps the access token in memory only and calls MDMS and audit-service through the cluster's gateway with it, so DIGIT records you on every change and your DIGIT roles decide what you may do.

Every developer runs it on their own machine with Docker Compose. Nothing is deployed.

## Prerequisites

- Docker with Compose v2.
- A DIGIT employee account on the cluster's state tenant, with roles that allow:
  - MDMS search: `/mdms-v2/v2/_search`, `/mdms-v2/v2/_count`, `/mdms-v2/schema/v1/_search`;
  - publishing a schema's records: `/mdms-v2/v2/_create/<schemaCode>` and `/mdms-v2/v2/_update/<schemaCode>` (granted per schema), unless publishing goes through the port-forward below;
  - history: `/audit-service/log/v1/_search`.
- audit-service recording MDMS changes on the cluster. Without it, editing and publishing still work, and the History tab says history is not available.

## Setup

```bash
cd mdms-leader-code
cp .env.example .env            # then edit .env
docker compose up -d --build
```

Then open **http://localhost:8085** and log in.

| `.env` variable | Meaning |
|---|---|
| `BASE_URL` | The cluster's domain, e.g. `https://unified-dev.digit.org`. The tool shows the cluster as the first part of it (`unified-dev`), coloured by environment so you never publish to the wrong one: dev green, qa amber, uat purple, and red for every other cluster, which is treated as production. |
| `MDMS_CONTEXT_PATH` | The MDMS-v2 context path on that cluster, e.g. `/egov-mdms-service` or `/mdms-v2`. |
| `MDMS_TENANT_ID` | The state-level tenant (e.g. `dev`, `pb`). You log in to it; city tenants come from its `tenant.tenants` master. |
| `KUBE_CONTEXT` | Optional. A kubectl context for `BASE_URL`'s cluster. When set, creates and updates go to the mdms-v2 service through a `kubectl port-forward` the tool opens itself (see below). Empty: everything goes through the gateway. |
| `MDMS_NAMESPACE` | Namespace of the mdms-v2 service for the port-forward. Default `egov`. |
| `LEDGER_PORT` | The local port of the tool. Default 8085. |

### Publishing through a port-forward (`KUBE_CONTEXT`)

DIGIT grants `_create/<schemaCode>` and `_update/<schemaCode>` one schema at a time, so an account can be refused for masters it has no action for. With `KUBE_CONTEXT` set:

- On start, the tool reads your `~/.kube/config` (mounted read-only; restart the tool after changing it) and runs `kubectl port-forward service/mdms-v2 :8080` in `MDMS_NAMESPACE`. kubectl picks a free local port, so it cannot collide with anything. If kubectl exits or mdms-v2 stops answering, the forward is restarted.
- You still log in with your DIGIT account. Reads, counts and history still go through the gateway.
- Only creates and updates go through the port-forward. The tool sends them with your user from the DIGIT login, and MDMS records you as the author.
- Before each write, the tool reads the schema both through the gateway and through the port-forward. If they differ (wrong context or namespace), nothing is written.
- The header shows **Writes port-forward** and its state.

What this gives up: the gateway's token and role check does not apply to these writes. mdms-v2 trusts the user in the request, so anyone with port-forward access to the cluster can write any master under any name. Use it only where your team accepts that.

Your kube context must log in by itself inside the container: a token or certificate in the kubeconfig works; exec plugins (`kubelogin`, `aws-iam-authenticator`, `gke-gcloud-auth-plugin`) are not installed in the image.

The tool listens on `127.0.0.1:8085` only.

**macOS (Docker Desktop):** start the tool with the bridge override (not yet tested on a Mac):
```bash
docker compose -f docker-compose.yml -f docker-compose.mac.yml up -d --build
```

**To switch cluster:** edit the cluster lines in `.env`, run `docker compose up -d`, and log in again.

**To update the tool:** `git pull`, then `docker compose up -d --build`.

## Using it

1. **Pick a schema and a record** on the left. Choosing a schema finds the tenants that hold records of it.
   - **Edit:** the left side is the record on the server, read-only. The right side is your version and is the only side you can edit. Paste JSON or edit it. If you paste a full MDMS record, the tool offers to keep only its `data`.
   - **Previous / Next** step through the changes. **Copy left to right** takes the server's version of the current change into yours.
   - **Beautify** (Shift+Alt+F) re-indents your version in the same style as the server side, so the diff shows only real changes. For invalid JSON it changes nothing and says which line and column to fix.
   - Opening another record loads it into both sides. If you have unpublished edits, the tool asks before discarding them, and so does closing the browser tab. Your edits survive switching to History and back.
2. **Validate** first re-reads the record from MDMS, so the left side and the diff show the real server version right now. If someone changed it since you opened it, their version appears on the left with the conflict summary. Validate then runs the checks MDMS runs:
   - the JSON schema, including required fields and types;
   - the `x-unique` fields;
   - `x-ref-schema` references, with tenant fallback;
   - unique fields cannot change on update.

   Problems are listed under the editor. The editor itself only flags JSON syntax errors while you type.
3. **Publish changes** asks you to confirm the cluster, and then:
   1. checks nobody changed the record since you loaded it;
   2. sends it to MDMS and waits until it is really saved;
   3. checks no one else's write landed at the same moment.
4. **History** lists every version MDMS recorded: who changed it, when, whether it was active, and whether the entry is signed. You can compare any two versions, or the server copy, and **Edit from the right version** to restore an older one.

Schema definitions are used by **New** to pre-fill required fields. They are not edited here, because MDMS has no schema update API.

Other buttons:

| Button | What it does | Changes MDMS? |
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
| Two people publish the same record within the same moment | MDMS has no version check of its own, so the later write can replace the earlier one without either person being told. Both versions are in the history. |
| MDMS accepted the change but has not saved it | MDMS saves asynchronously (Kafka, then the persister). The tool waits up to 30 s for the row to appear. If it doesn't, the result is **unconfirmed**; reload the record later to check. |
| Your DIGIT role may not publish that schema | The gateway refuses it and nothing is written; the tool says which role permission is missing. With `KUBE_CONTEXT` set, writes skip the gateway and are not refused. |
| The port-forward points at another cluster or namespace | The schema read through it differs from the gateway's, so the write is refused and nothing is written. |
| Your DIGIT session expired | The tool shows the login screen again. Unpublished edits are lost, so copy them first if the session is close to its end (7 days). |
| Creating a record whose unique identifier exists (even inactive) | Refused with "update it" or "reactivate it". MDMS's own check ignores inactive rows, and the database would reject the duplicate silently. |
| Someone changed MDMS directly (kubectl, another UI) | The change is in the record's history like any other, and the stale-edit check above protects it. |

## Known limits

- Records created before MDMS changes were audited have no create entry; the History tab says so, and their oldest version shown is not the original.
- The editor runs in the browser. Integers beyond 2^53 lose precision on screen, so check such values before publishing. Decimals like `0.10` are sent exactly as typed.

## Development

```bash
cd backend  && mvn test          # unit tests
cd frontend && npm install && npm test && npm run dev   # UI on :5173, API proxied to :8085
```
