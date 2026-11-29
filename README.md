# MDMS Ledger

The local tool for changing MDMS-v2 master data on DIGIT clusters safely.

- Shows a side-by-side diff against the live server and validates like MDMS does.
- Refuses to overwrite someone else's newer change.
- Shows every record's version history (who changed it and when), read from audit-service.
- You log in with your own DIGIT account, so every change is recorded under you.

## What's in the repo

```
mdms-ledger/
└── mdms-leader-code/        the tool (Docker Compose: UI + backend)
```

## Getting started

To install every prerequisite in one go (Ubuntu/Debian or macOS), run `bash setup-local.sh`. See [LOCALSETUP.md](LOCALSETUP.md) for the details and the manual steps.

You need:
- Docker;
- your own DIGIT employee account on the cluster.

Anyone can clone the repo: `git clone https://github.com/ritikegov/mdms-ledger.git`.

```bash
cd mdms-leader-code
cp .env.example .env            # set the cluster, MDMS URL and context path, tenant
docker compose up -d --build
# open http://localhost:8085
```

Full setup, usage and the safety guarantees are in [mdms-leader-code/README.md](mdms-leader-code/README.md).

To update the tool: `git pull`, then `docker compose up -d --build`.

## Rules for this repo

- **Never commit `.env`.** It is gitignored.
