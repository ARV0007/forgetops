# Every number that could cost money has a limit here (Always Free, checked on 29 Dec 2026):
#   Ampere A1: 2 OCPUs and 12 GB in total | disks: 200 GB in total | software-protected keys: free
# free_check.py checks the finished plan once more, before anything is created.

variable "tenancy_ocid" {
  description = "Your tenancy's OCID (Oracle Cloud console: profile menu > Tenancy)."
  type        = string
  validation {
    condition     = startswith(var.tenancy_ocid, "ocid1.tenancy.")
    error_message = "This is not a tenancy OCID; it starts with ocid1.tenancy."
  }
}

variable "region" {
  description = "Your HOME region, for example ap-mumbai-1. Always Free exists only there."
  type        = string
}

variable "oci_profile" {
  description = "Profile in ~/.oci/config."
  type        = string
  default     = "DEFAULT"
}

variable "admin_cidr" {
  description = "The only address that may use SSH: yours, as x.x.x.x/32."
  type        = string
  validation {
    condition     = can(cidrhost(var.admin_cidr, 0)) && endswith(var.admin_cidr, "/32")
    error_message = "One single address, please: x.x.x.x/32. SSH is never open to the whole internet."
  }
}

variable "ssh_public_key" {
  description = "The PUBLIC half of your SSH key (the line in ~/.ssh/id_ed25519.pub)."
  type        = string
  validation {
    condition     = can(regex("^(ssh-ed25519|ssh-rsa|ecdsa-sha2-[a-z0-9-]+) [A-Za-z0-9+/=]+", var.ssh_public_key))
    error_message = "This is not a public SSH key. Never paste the private one."
  }
}

variable "alert_email" {
  description = "Gets a mail as soon as this project costs anything at all."
  type        = string
  validation {
    condition     = can(regex("^[^@ ]+@[^@ ]+\\.[^@ ]+$", var.alert_email))
    error_message = "This is not an e-mail address."
  }
}

variable "ocpus" {
  description = "Processor cores."
  type        = number
  default     = 2
  validation {
    condition     = var.ocpus >= 1 && var.ocpus <= 2
    error_message = "Always Free ends at 2 OCPUs. More would cost money."
  }
}

variable "memory_gb" {
  description = "Memory in GB."
  type        = number
  default     = 12
  validation {
    condition     = var.memory_gb >= 6 && var.memory_gb <= 12
    error_message = "Always Free ends at 12 GB. More would cost money (and below 6 GB ForgetOps doesn't fit)."
  }
}

variable "boot_gb" {
  description = "Size of the system disk in GB."
  type        = number
  default     = 50
  validation {
    condition     = var.boot_gb >= 50
    error_message = "A system disk has at least 50 GB."
  }
}

variable "data_gb" {
  description = "Size of the data disk in GB."
  type        = number
  default     = 100
  validation {
    condition     = var.data_gb >= 50 && var.data_gb + var.boot_gb <= 200
    error_message = "Always Free ends at 200 GB for all disks together. More would cost money."
  }
}

variable "availability_domain" {
  description = "Which data centre (0, 1 or 2). Try another one if Oracle says 'Out of host capacity'."
  type        = number
  default     = 0
}

variable "open_web" {
  description = "Open ports 80 and 443 to the internet. Stays closed until there is something to see (Day 22)."
  type        = bool
  default     = false
}

variable "demo" {
  description = "true: this server only runs the public demo (demo/live), and the web ports are open."
  type        = bool
  default     = false
}

variable "demo_site" {
  description = "A name of your own for the demo, pointing to the server. Empty: a free name made from the address (sslip.io)."
  type        = string
  default     = ""
  validation {
    condition     = can(regex("^([a-z0-9-]+\\.)*[a-z0-9-]*$", var.demo_site))
    error_message = "Only a name like demo.example.org, without https://."
  }
}
