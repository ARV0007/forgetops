# The server

One free server at Oracle, written down as code. `scripts/server.sh plan` shows what would be created and checks that
it costs nothing. Only `scripts/server.sh apply` creates it, and only after you typed `yes`.

| Part | What | Free up to |
|---|---|---|
| server.tf | 2 Arm cores, 12 GB memory, 50 GB system disk, 100 GB data disk | 2 cores, 12 GB, 200 GB |
| network.tf | one network; SSH from your address only; web closed, except for the demo | 2 networks |
| seal.tf | one key in Oracle's vault that unlocks our own vault | software keys: no limit |
| budget.tf | a mail as soon as anything costs money | |
| server/ | what the empty server does at its first start: disk, firewall, k3s | |
| free_check.py | reads the finished plan and refuses what it doesn't know to be free | |

## Creating it for real (once)

1. **Account.** Sign up at oracle.com/cloud/free. Oracle asks for a card to check who you are: type it in yourself and
   never send it to anyone. Choose the **home region** carefully (India: Mumbai or Hyderabad). It can't be changed
   later, and the free server exists only there.
2. **Key for this computer.** In Oracle's console: profile picture (top right) > User settings > API keys > Add API
   key > Generate API key pair > download the private key > Add. Oracle then shows a text for a file.
3. **Put both in place** (Terminal):
   ```
   mkdir -p ~/.oci && chmod 700 ~/.oci
   mv ~/Downloads/*.pem ~/.oci/oracle.pem && chmod 600 ~/.oci/oracle.pem
   open -e ~/.oci/config        # if it doesn't exist yet: touch ~/.oci/config first
   ```
   Paste Oracle's text there, and change the last line to `key_file=/Users/YOUR-NAME/.oci/oracle.pem`.
4. **SSH key**, if `~/.ssh/id_ed25519.pub` doesn't exist: `ssh-keygen -t ed25519`
5. **Your values**: `cp infra/terraform.tfvars.example infra/terraform.tfvars`, then fill in the five lines.
6. `scripts/server.sh plan`. Read it. The last line must say **FREE**.
7. `scripts/server.sh apply`, type `yes`, wait. Then `scripts/server.sh output` shows the address.
8. After about 5 to 10 minutes: `ssh ubuntu@ADDRESS "sudo tail -3 /var/log/cloud-init-output.log; sudo kubectl get nodes"`

## Only the public demo

`demo = true` in terraform.tfvars makes a simpler server: Docker instead of Kubernetes, and `demo/live`. Steps 1 to 7
are the same. After about 15 minutes, open `https://` + the address with dashes + `.sslip.io`, for example
`https://203-0-113-7.sslip.io`. To look at it: `ssh ubuntu@ADDRESS "sudo journalctl -u forgetops-demo -n 30"`.

## When something is wrong

- **Out of host capacity**: no free server left at the moment. Try again later, or `availability_domain = 1` in
  terraform.tfvars if your region has more than one data centre.
- **404 or NotAuthorized right after the first apply**: Oracle needs a minute to notice the new compartment. Apply again.
- **SSH doesn't answer any more**: your home address has changed. Put the new one into admin_cidr and apply.
- **The server is gone**: Oracle takes back free servers that do nothing for a week. Apply again: a new server gets the
  old data disk and carries on.
- `infra/terraform.tfstate` is the memory of what was created. Git ignores it; don't delete it.
