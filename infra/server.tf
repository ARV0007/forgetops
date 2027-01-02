locals {
  shape = "VM.Standard.A1.Flex"
}

module "oracle" {
  source       = "./lookup"
  tenancy_ocid = var.tenancy_ocid
  shape        = local.shape
}

module "setup" {
  source    = "./server"
  demo      = var.demo
  demo_site = var.demo_site
}

resource "oci_core_instance" "server" {
  compartment_id      = oci_identity_compartment.forgetops.id
  availability_domain = module.oracle.data_centres[var.availability_domain]
  display_name        = "forgetops"
  shape               = local.shape

  shape_config {
    ocpus         = var.ocpus
    memory_in_gbs = var.memory_gb
  }

  source_details {
    source_type             = "image"
    source_id               = module.oracle.ubuntu_image
    boot_volume_size_in_gbs = var.boot_gb
  }

  create_vnic_details {
    subnet_id        = oci_core_subnet.public.id
    assign_public_ip = true
    hostname_label   = "forgetops"
  }

  # The old metadata service answers anyone who can make the server fetch a URL. Only the new one, which wants a header.
  instance_options {
    are_legacy_imds_endpoints_disabled = true
  }

  metadata = {
    ssh_authorized_keys = var.ssh_public_key
    user_data           = base64encode(module.setup.cloud_init)
  }

  lifecycle {
    # A newer Ubuntu image or an edited setup file must not silently replace the running server.
    ignore_changes = [source_details[0].source_id, metadata["user_data"]]

    precondition {
      condition     = var.region == module.oracle.home_region
      error_message = "Always Free exists only in your home region. Set region to it, or this would cost money."
    }
    precondition {
      condition     = length(base64encode(module.setup.cloud_init)) < 32000
      error_message = "The setup files are too big: Oracle accepts at most 32,000 bytes."
    }
  }
}

# Oracle may take back an idle free server. So everything worth keeping (the cluster, the databases, the key vault)
# lives on a disk of its own, which stays when the server goes.
resource "oci_core_volume" "data" {
  compartment_id      = oci_identity_compartment.forgetops.id
  availability_domain = module.oracle.data_centres[var.availability_domain]
  display_name        = "forgetops-data"
  size_in_gbs         = var.data_gb
  vpus_per_gb         = 10 # "balanced", the one that is free

  lifecycle {
    prevent_destroy = true
  }
}

resource "oci_core_volume_attachment" "data" {
  attachment_type = "paravirtualized"
  instance_id     = oci_core_instance.server.id
  volume_id       = oci_core_volume.data.id
  device          = "/dev/oracleoci/oraclevdb"
  display_name    = "forgetops-data"
}
