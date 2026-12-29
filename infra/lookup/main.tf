# Questions to Oracle that change nothing: where is home, which data centres are there, what is the newest Ubuntu?
terraform {
  required_providers {
    oci = { source = "oracle/oci" }
  }
}

variable "tenancy_ocid" { type = string }
variable "shape" { type = string }

data "oci_identity_region_subscriptions" "mine" {
  tenancy_id = var.tenancy_ocid
}

data "oci_identity_availability_domains" "all" {
  compartment_id = var.tenancy_ocid
}

data "oci_core_images" "ubuntu" {
  compartment_id           = var.tenancy_ocid
  operating_system         = "Canonical Ubuntu"
  operating_system_version = "24.04"
  shape                    = var.shape
  sort_by                  = "TIMECREATED"
  sort_order               = "DESC"
}

output "home_region" {
  value = one([for r in data.oci_identity_region_subscriptions.mine.region_subscriptions : r.region_name if r.is_home_region])
}

output "data_centres" {
  value = [for d in data.oci_identity_availability_domains.all.availability_domains : d.name]
}

output "ubuntu_image" {
  value = data.oci_core_images.ubuntu.images[0].id
}
