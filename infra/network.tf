# Everything of this project lives in a compartment of its own: easy to look at, easy to remove.
resource "oci_identity_compartment" "forgetops" {
  compartment_id = var.tenancy_ocid
  name           = "forgetops"
  description    = "ForgetOps: provable erasure from AI systems"
  enable_delete  = true
}

resource "oci_core_vcn" "main" {
  compartment_id = oci_identity_compartment.forgetops.id
  cidr_blocks    = ["10.0.0.0/16"]
  display_name   = "forgetops"
  dns_label      = "forgetops"
}

resource "oci_core_internet_gateway" "main" {
  compartment_id = oci_identity_compartment.forgetops.id
  vcn_id         = oci_core_vcn.main.id
  display_name   = "forgetops"
}

resource "oci_core_route_table" "main" {
  compartment_id = oci_identity_compartment.forgetops.id
  vcn_id         = oci_core_vcn.main.id
  display_name   = "forgetops"

  route_rules {
    destination       = "0.0.0.0/0"
    network_entity_id = oci_core_internet_gateway.main.id
  }
}

# Oracle creates a "default security list" with SSH open to the whole world. Empty it, so nobody uses it by accident.
resource "oci_core_default_security_list" "nothing" {
  manage_default_resource_id = oci_core_vcn.main.default_security_list_id
}

locals {
  web_ports = var.open_web || var.demo ? [80, 443] : []
}

resource "oci_core_security_list" "server" {
  compartment_id = oci_identity_compartment.forgetops.id
  vcn_id         = oci_core_vcn.main.id
  display_name   = "forgetops-server"

  egress_security_rules {
    description = "The server may call out (updates, container images, Oracle's key service)"
    destination = "0.0.0.0/0"
    protocol    = "all"
  }

  ingress_security_rules {
    description = "SSH, only from the admin's address"
    source      = var.admin_cidr
    protocol    = "6" # TCP
    tcp_options {
      min = 22
      max = 22
    }
  }

  # The Kubernetes API (6443) is never opened: it is used through the SSH tunnel.
  dynamic "ingress_security_rules" {
    for_each = local.web_ports
    content {
      description = "Web"
      source      = "0.0.0.0/0"
      protocol    = "6"
      tcp_options {
        min = ingress_security_rules.value
        max = ingress_security_rules.value
      }
    }
  }
}

resource "oci_core_subnet" "public" {
  compartment_id    = oci_identity_compartment.forgetops.id
  vcn_id            = oci_core_vcn.main.id
  cidr_block        = "10.0.1.0/24"
  display_name      = "forgetops-public"
  dns_label         = "public"
  route_table_id    = oci_core_route_table.main.id
  security_list_ids = [oci_core_security_list.server.id]
}
