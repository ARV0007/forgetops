#!/bin/bash
# Runs inside the toolbox (Ubuntu 24.04, like the server): is the first-start text correct, and does it contain
# exactly the files from infra/server?
set -eu
W=$(mktemp -d); cp -r /infra/server "$W/"; cd "$W/server"
export TF_DATA_DIR="$W/tofu"
tofu init -input=false >/dev/null
for demo in false true; do
tofu apply -auto-approve -input=false -var "demo=$demo" -var demo_site=demo.example.org >/dev/null
tofu output -raw cloud_init > "$W/user-data"
cloud-init schema -c "$W/user-data"
python3 - "$W/user-data" "$demo" <<'P'
import base64, gzip, os, sys, yaml
d = yaml.safe_load(open(sys.argv[1]))
for f in d["write_files"]:
    name = os.path.basename(f["path"])
    same = gzip.decompress(base64.b64decode(f["content"])) == open("/infra/server/" + name, "rb").read()
    if not same or f["permissions"] not in ("0600", "0700"):
        sys.exit(f"{f['path']} arrives broken")
wanted = [["/opt/forgetops/demo.sh", "demo.example.org"]] if sys.argv[2] == "true" else [["/opt/forgetops/bootstrap.sh"]]
if d["runcmd"] != wanted or ("docker.io" in d["packages"]) != (sys.argv[2] == "true"):
    sys.exit("The first start does the wrong thing")
print(f"{len(d['write_files'])} files arrive unchanged; {len(base64.b64encode(open(sys.argv[1], 'rb').read()))} of 32000 bytes used")
P
done
shellcheck -S error /infra/server/bootstrap.sh /infra/server/demo.sh /infra/tests/*.sh
echo "ALL OK"
