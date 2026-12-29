#!/bin/bash
# Runs inside the toolbox (Ubuntu 24.04, like the server): is the first-start text correct, and does it contain
# exactly the files from infra/server?
set -eu
W=$(mktemp -d); cp -r /infra/server "$W/"; cd "$W/server"
export TF_DATA_DIR="$W/tofu"
tofu init -input=false >/dev/null && tofu apply -auto-approve -input=false >/dev/null
tofu output -raw cloud_init > "$W/user-data"
cloud-init schema -c "$W/user-data"
python3 - "$W/user-data" <<'P'
import base64, gzip, os, sys, yaml
d = yaml.safe_load(open(sys.argv[1]))
for f in d["write_files"]:
    name = os.path.basename(f["path"])
    same = gzip.decompress(base64.b64decode(f["content"])) == open("/infra/server/" + name, "rb").read()
    if not same or f["permissions"] not in ("0600", "0700"):
        sys.exit(f"{f['path']} arrives broken")
print(f"{len(d['write_files'])} files arrive unchanged; {len(base64.b64encode(open(sys.argv[1], 'rb').read()))} of 32000 bytes used")
P
shellcheck -S error /infra/server/bootstrap.sh /infra/tests/*.sh
echo "ALL OK"
