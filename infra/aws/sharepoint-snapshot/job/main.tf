# Official NixOS AMI (NixOS project account), same lookup as ../../main.tf.
data "aws_ami" "nixos" {
  owners      = ["427812963091"]
  most_recent = true

  filter {
    name   = "name"
    values = [var.ami_name_filter]
  }
  filter {
    name   = "architecture"
    values = ["x86_64"]
  }
}

data "aws_vpc" "default" {
  default = true
}

data "aws_subnets" "default" {
  filter {
    name   = "vpc-id"
    values = [data.aws_vpc.default.id]
  }
  filter {
    name   = "default-for-az"
    values = ["true"]
  }
}

# No inbound at all; outbound for SharePoint, GitHub, cache.nixos.org, S3.
resource "aws_security_group" "job" {
  name        = "sharepoint-snapshot-job"
  description = "sharepoint-snapshot job: no inbound, all outbound"
  vpc_id      = data.aws_vpc.default.id

  tags = { Name = "sharepoint-snapshot-job" }
}

resource "aws_vpc_security_group_egress_rule" "all_v4" {
  security_group_id = aws_security_group.job.id
  ip_protocol       = "-1"
  cidr_ipv4         = "0.0.0.0/0"
}

resource "aws_vpc_security_group_egress_rule" "all_v6" {
  security_group_id = aws_security_group.job.id
  ip_protocol       = "-1"
  cidr_ipv6         = "::/0"
}

resource "aws_instance" "job" {
  ami                    = data.aws_ami.nixos.id
  instance_type          = var.instance_type
  subnet_id              = sort(data.aws_subnets.default.ids)[0]
  vpc_security_group_ids = [aws_security_group.job.id]
  iam_instance_profile   = aws_iam_instance_profile.job.name

  # Outbound without a NAT gateway.
  associate_public_ip_address = true

  # The job powers the box off at the end: that terminates it, and the
  # volume goes with it.
  instance_initiated_shutdown_behavior = "terminate"

  user_data = templatefile("${path.module}/user-data.sh.tftpl", {
    rev    = var.rev
    region = var.region
    bucket = var.bucket_name
    param  = var.param_name
  })
  user_data_replace_on_change = true

  metadata_options {
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  root_block_device {
    volume_type           = "gp3"
    volume_size           = var.root_volume_gib
    encrypted             = true
    delete_on_termination = true
    # default_tags don't reach root volumes: tag it for the budget filter.
    tags = { Name = "sharepoint-snapshot-job-root", Project = var.cost_tag }
  }

  tags = { Name = "sharepoint-snapshot-job" }

  lifecycle {
    ignore_changes = [ami]
  }
}
