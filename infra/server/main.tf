# Packs the files in this folder into one text ("cloud-init") that the empty server carries out at its first start.
locals {
  files = {
    "/etc/rancher/k3s/config.yaml"           = "config.yaml"
    "/etc/rancher/k3s/admission.yaml"        = "admission.yaml"
    "/etc/rancher/k3s/audit.yaml"            = "audit.yaml"
    "/etc/sysctl.d/90-kubelet.conf"          = "90-kubelet.conf"
    "/etc/systemd/system/k3s.service"        = "k3s.service"
    "/opt/forgetops/manifests/baseline.yaml" = "baseline.yaml"
    "/opt/forgetops/k3s.lock"                = "k3s.lock"
    "/opt/forgetops/bootstrap.sh"            = "bootstrap.sh"
  }
}

output "cloud_init" {
  value = join("\n", ["#cloud-config", yamlencode({
    package_update  = true
    package_upgrade = true
    packages        = ["unattended-upgrades", "iptables-persistent"]
    ssh_pwauth      = false
    disable_root    = true
    write_files = [for target, name in local.files : {
      path        = target
      encoding    = "gz+b64"
      content     = base64gzip(file("${path.module}/${name}"))
      permissions = endswith(target, ".sh") ? "0700" : "0600"
    }]
    runcmd = [["/opt/forgetops/bootstrap.sh"]]
  })])
}
