# SharePoint snapshot one-off job: instance, role, SG. Destroy after the run;
# the bucket (../bucket) stays.
#
# Local validation without a backend: tofu init -backend=false && tofu validate
terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }

  # Partial configuration: bucket/key/region/use_lockfile come from
  # backend.hcl (see ../backend.hcl.example).
  backend "s3" {}
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project   = var.cost_tag
      ManagedBy = "opentofu/nixconf"
    }
  }
}
