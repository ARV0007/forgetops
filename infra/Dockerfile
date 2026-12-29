# The toolbox: OpenTofu on the same Ubuntu the server runs. Nothing has to be installed on your computer.
FROM ghcr.io/opentofu/opentofu:1.13.11-minimal AS tofu

FROM ubuntu:24.04
RUN apt-get update -q && DEBIAN_FRONTEND=noninteractive apt-get install -y -q --no-install-recommends \
      ca-certificates git python3 e2fsprogs cloud-init shellcheck && rm -rf /var/lib/apt/lists/*
COPY --from=tofu /usr/local/bin/tofu /usr/local/bin/tofu
# Downloads live outside /infra, so they are still there when your own folder is mounted over it.
ENV TF_DATA_DIR=/opt/tofu TF_IN_AUTOMATION=1 CHECKPOINT_DISABLE=1
WORKDIR /infra
COPY versions.tf .terraform.lock.hcl* ./
RUN tofu init -input=false
COPY . .
RUN tofu init -input=false
