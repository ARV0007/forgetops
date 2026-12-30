# The toolbox: OpenTofu on the same Ubuntu the server runs. Nothing has to be installed on your computer.
FROM ghcr.io/opentofu/opentofu:1.13.11-minimal AS tofu

FROM ubuntu:24.04
RUN apt-get update -q && DEBIAN_FRONTEND=noninteractive apt-get install -y -q --no-install-recommends \
      ca-certificates git python3 e2fsprogs cloud-init shellcheck && rm -rf /var/lib/apt/lists/*
COPY --from=tofu /usr/local/bin/tofu /usr/local/bin/tofu
# Downloads live outside /infra, so they are still there when your own folder is mounted over it.
# Patient with a bad connection: longer time limits, more tries.
ENV TF_DATA_DIR=/opt/tofu TF_IN_AUTOMATION=1 CHECKPOINT_DISABLE=1 \
    TF_REGISTRY_CLIENT_TIMEOUT=60 TF_REGISTRY_DISCOVERY_RETRY=8 TF_PROVIDER_DOWNLOAD_RETRY=8
WORKDIR /infra
# The big download depends on versions.tf only, so it happens again only when a version changes.
COPY versions.tf ./
RUN tofu init -input=false
# Now with the fingerprints from Git: a plugin that doesn't match .terraform.lock.hcl is refused here.
COPY . .
RUN tofu init -input=false
