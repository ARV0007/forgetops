# Day 20 decided: people's keys do NOT live in Oracle's vault (deleting one takes days and can be cancelled).
# One single key does a different job: it unlocks our own key vault (OpenBao) when the server starts.

resource "oci_kms_vault" "seal" {
  compartment_id = oci_identity_compartment.forgetops.id
  display_name   = "forgetops-seal"
  vault_type     = "DEFAULT" # VIRTUAL_PRIVATE costs a lot
}

resource "oci_kms_key" "seal" {
  compartment_id      = oci_identity_compartment.forgetops.id
  display_name        = "forgetops-seal"
  management_endpoint = oci_kms_vault.seal.management_endpoint
  protection_mode     = "SOFTWARE" # free without a limit

  key_shape {
    algorithm = "AES"
    length    = 32
  }

  lifecycle {
    prevent_destroy = true # without this key OpenBao can never be opened again: everybody would be forgotten
  }
}

# "This one server": the server proves who it is, so no password for Oracle lies on it.
resource "oci_identity_dynamic_group" "server" {
  compartment_id = var.tenancy_ocid
  name           = "forgetops-server"
  description    = "Only the ForgetOps server"
  matching_rule  = "ALL {instance.id = '${oci_core_instance.server.id}'}"
}

resource "oci_identity_policy" "unseal" {
  compartment_id = oci_identity_compartment.forgetops.id
  name           = "forgetops-unseal"
  description    = "The server may use the seal key, and do nothing else in this account"
  statements = [
    "Allow dynamic-group ${oci_identity_dynamic_group.server.name} to use keys in compartment id ${oci_identity_compartment.forgetops.id} where target.key.id = '${oci_kms_key.seal.id}'",
  ]
}
