variable "region" {
  description = "AWS region."
  type        = string
  default     = "eu-central-1"
}

variable "cost_tag" {
  description = "Value of the Project tag on every resource (budget filter in infra/aws/budget.tf)."
  type        = string
  default     = "agent-box"
}

variable "bucket_name" {
  description = "Snapshot bucket: the bucket root's bucket_name output."
  type        = string
}

variable "rev" {
  description = "nixconf commit (40 hex chars) the job runs from."
  type        = string

  validation {
    condition     = can(regex("^[0-9a-f]{40}$", var.rev))
    error_message = "rev must be a full 40-character lowercase commit hash."
  }
}

variable "param_name" {
  description = "SSM SecureString holding the rclone config (created by hand, not by tofu)."
  type        = string
  default     = "/sharepoint-snapshot/rclone-conf"
}

variable "instance_type" {
  description = "On-demand; a spot interruption would kill the job."
  type        = string
  default     = "m7i.large"
}

variable "root_volume_gib" {
  description = "Single gp3 root volume (snapshot + archives staging); the NixOS AMI grows the root on boot."
  type        = number
  default     = 270
}

variable "ami_name_filter" {
  description = "Official NixOS AMI name pattern (owner 427812963091)."
  type        = string
  default     = "nixos/25.11*-x86_64-linux"
}
