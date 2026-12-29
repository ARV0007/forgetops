output "server_ip" {
  value = oci_core_instance.server.public_ip
}

output "ssh" {
  value = "ssh ubuntu@${oci_core_instance.server.public_ip}"
}

output "kubernetes_tunnel" {
  description = "Run this in a second window; then kubectl works against 127.0.0.1:6443."
  value       = "ssh -N -L 6443:127.0.0.1:6443 ubuntu@${oci_core_instance.server.public_ip}"
}

# What OpenBao needs for its seal on Day 22. Names and addresses, no secrets.
output "seal" {
  value = {
    key_id              = oci_kms_key.seal.id
    crypto_endpoint     = oci_kms_vault.seal.crypto_endpoint
    management_endpoint = oci_kms_vault.seal.management_endpoint
  }
}
