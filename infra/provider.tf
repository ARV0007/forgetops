# Reads ~/.oci/config on your own computer. No key or password ever stands in these files.
provider "oci" {
  config_file_profile = var.oci_profile
  region              = var.region
}
