# Plans the whole server against a pretend Oracle: no account, no internet, nothing is created.
mock_provider "oci" {}

override_module {
  target = module.oracle
  outputs = {
    home_region  = "ap-mumbai-1"
    data_centres = ["AD-1"]
    ubuntu_image = "ocid1.image.oc1..pretend"
  }
}

variables {
  tenancy_ocid   = "ocid1.tenancy.oc1..pretend"
  region         = "ap-mumbai-1"
  admin_cidr     = "203.0.113.7/32"
  ssh_public_key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPretendPretendPretendPretend admin"
  alert_email    = "admin@example.com"
}

run "the_server_as_it_is" {
  command = plan

  assert {
    condition     = oci_core_instance.server.shape == "VM.Standard.A1.Flex" && oci_core_instance.server.shape_config[0].ocpus == 2 && oci_core_instance.server.shape_config[0].memory_in_gbs == 12
    error_message = "Not the free server."
  }
  assert {
    condition     = tonumber(oci_core_volume.data.size_in_gbs) + tonumber(oci_core_instance.server.source_details[0].boot_volume_size_in_gbs) <= 200
    error_message = "More disk than is free."
  }
  assert {
    condition     = oci_kms_key.seal.protection_mode == "SOFTWARE" && oci_kms_vault.seal.vault_type == "DEFAULT"
    error_message = "This kind of key costs money."
  }
  assert {
    condition     = oci_core_instance.server.instance_options[0].are_legacy_imds_endpoints_disabled
    error_message = "The old metadata service must be off."
  }
  assert {
    condition     = length([for r in oci_core_security_list.server.ingress_security_rules : r if r.source == "0.0.0.0/0"]) == 0
    error_message = "Something is open to the whole internet."
  }
  assert {
    condition     = length([for r in oci_core_security_list.server.ingress_security_rules : r if r.source == "203.0.113.7/32"]) == 1
    error_message = "The admin can't get in."
  }
  assert {
    condition     = yamldecode(module.setup.cloud_init).ssh_pwauth == false
    error_message = "SSH with passwords must be off."
  }
}

run "the_web_opens_only_on_request" {
  command = plan
  variables { open_web = true }
  assert {
    condition     = toset(local.web_ports) == toset([80, 443])
    error_message = "Only 80 and 443 may open."
  }
  assert {
    condition     = length([for r in oci_core_security_list.server.ingress_security_rules : r if r.source == "0.0.0.0/0"]) == 2
    error_message = "Exactly two ports may be open to everybody."
  }
}

run "four_cores_cost_money" {
  command = plan
  variables { ocpus = 4 }
  expect_failures = [var.ocpus]
}

run "more_memory_costs_money" {
  command = plan
  variables { memory_gb = 24 }
  expect_failures = [var.memory_gb]
}

run "bigger_disks_cost_money" {
  command = plan
  variables { data_gb = 151 }
  expect_failures = [var.data_gb]
}

run "another_region_costs_money" {
  command = plan
  variables { region = "eu-frankfurt-1" }
  expect_failures = [oci_core_instance.server]
}

run "ssh_for_everybody_is_refused" {
  command = plan
  variables { admin_cidr = "0.0.0.0/0" }
  expect_failures = [var.admin_cidr]
}

run "a_private_key_is_refused" {
  command = plan
  variables { ssh_public_key = "-----BEGIN OPENSSH PRIVATE KEY-----" }
  expect_failures = [var.ssh_public_key]
}

run "the_demo_opens_the_web_and_nothing_else" {
  command = plan
  variables { demo = true }
  assert {
    condition     = toset(local.web_ports) == toset([80, 443])
    error_message = "The demo needs 80 and 443."
  }
  assert {
    condition     = length([for r in oci_core_security_list.server.ingress_security_rules : r if r.source == "0.0.0.0/0"]) == 2
    error_message = "Exactly two ports may be open to everybody."
  }
}

run "a_link_is_not_a_name" {
  command = plan
  variables { demo_site = "https://demo.example.org" }
  expect_failures = [var.demo_site]
}
