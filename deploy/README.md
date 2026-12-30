# Deployment

| Folder | What |
|---|---|
| ../Dockerfile | the app as an image: small layers, not root, no secrets |
| chart/ | everything that runs, as a Helm chart: the app, Postgres, Qdrant, Temporal, OpenBao, Ollama |
| argocd/ | "the cluster looks like Git": which repository, which rooms, which kinds of things |
| secrets.sh | makes the secrets once, straight in the cluster |
| install.sh | puts Argo CD and the two files above into a cluster |

`scripts/day22-verify.command` does all of this on your own computer.

## A new version

Change the code, build an image with a new tag, write the tag into `chart/values.yaml`, commit, push. Argo CD sees the
commit within three minutes. To go back, revert the commit. Nobody types `kubectl apply` any more.

## On the real server (not done yet)

It needs the server (`infra/README.md`), the repository on GitHub with a read-only key for Argo CD, and the image in a
registry (Day 23 builds it there). Then, through the SSH tunnel: `REPO=... deploy/install.sh`.

**The secrets exist only in the cluster.** Whoever loses the secret `openbao` loses every person's key: the vault can't
be opened again. Copy it once to a safe place that isn't this server (a password manager, for example).
