terraform {
  required_version = ">= 1.10.0" # OpenTofu

  required_providers {
    oci = {
      source  = "oracle/oci"
      version = "10.1.0"
    }
  }
}
