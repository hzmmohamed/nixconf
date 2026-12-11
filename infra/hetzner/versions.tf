# VPN exit host "yarrow" on Hetzner Cloud (docs/plans/2026-12-11-vpn-exit-design.md).
#
# Driven by scripts/hetzner/tofu.sh (plan | apply): it writes backend.hcl from
# infra/aws/backend.hcl (same bucket, key hetzner/terraform.tfstate) and hands
# HCLOUD_TOKEN from sops (secrets/admin/hetzner.yaml) to tofu's environment only.
# yarrow.auto.tfvars and backend.hcl are gitignored (see the *.example files).
#
# Local validation without a backend or credentials:
#   tofu init -backend=false && tofu validate
terraform {
  required_version = ">= 1.10"

  required_providers {
    hcloud = {
      source  = "hetznercloud/hcloud"
      version = "~> 1.71"
    }
  }

  backend "s3" {}
}

# Token from the environment (HCLOUD_TOKEN), set by scripts/hetzner/tofu.sh.
provider "hcloud" {}
