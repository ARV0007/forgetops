# The public demo: the real system for one visitor at a time

A visitor lets Priya write to the shop, tries to get her data out of the shop's AI with three questions of his own,
watches the attacker and the erasure, and asks the same AI again. Everything is real, nothing is recorded.

```
visitor --> web (HTTPS) --> gate --> ForgetOps --> Postgres, Qdrant, OpenBao, Temporal, Ollama
                             |
                             '--> "this shop is used" --> run.sh throws it away and builds an empty one
```

| File | What |
|---|---|
| gate.py | the only part strangers can reach: queue, limits, the visitor's clicks and questions |
| run.sh | starts everything; after each visit a new, empty shop with new keys |
| compose.yml | the containers; every database lives in memory only |
| Caddyfile | HTTPS |
| robot.py | visits the demo by itself and measures it (GitHub Actions: `live demo`) |

## Three places to run it

**On your computer:** `demo/live/run.sh`, then http://localhost:8090

**In GitHub Codespaces**, for anybody with a GitHub account:
https://codespaces.new/ARV0007/forgetops?devcontainer_path=.devcontainer/live/devcontainer.json

**On the free server at Oracle:** `demo = true` in `infra/terraform.tfvars`, then `scripts/server.sh apply`
(all steps: [infra/README.md](../../infra/README.md)). The address is `https://1-2-3-4.sslip.io`, made from the
server's number, or your own name (`demo_site`). The server takes the newest version from Git once a day.

## What can go wrong when strangers come

- **Nobody sees what another visitor wrote.** One at a time, and the whole shop is replaced in between. Nothing is
  written to a disk. The page asks people not to write anything real about themselves.
- **Limits:** 3 questions before and 3 after, 200 characters each; 6 visits per hour and address; 12 people waiting;
  4 minutes without a click or 45 minutes in all, then it's the next one's turn.
- **The gate has no rights.** Not root, no Docker, a read-only disk. It can only say "this shop is used". It knows the
  keys of the current shop, and those die with it.
- **The shop has no internet.** Whatever somebody talks the AI into, it can't send it anywhere.
- **Addresses** are kept in memory for an hour, for the limits. There is no list of visitors.
- **Not covered:** many addresses at once can fill the queue. Then the demo is busy, and the recording still works.
