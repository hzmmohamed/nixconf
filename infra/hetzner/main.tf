locals {
  labels = { project = "vpn-exit", managed_by = "opentofu-nixconf" }
}

resource "hcloud_ssh_key" "install" {
  for_each   = { for i, k in var.ssh_public_keys : tostring(i) => k }
  name       = "${var.name}-install-${each.key}"
  public_key = each.value
  labels     = local.labels
}

# Primary IPs outlive the server (auto_delete = false): a rebuilt server keeps
# the address in the clients' wg-quick Endpoint.
resource "hcloud_primary_ip" "v4" {
  name        = "${var.name}-v4"
  type        = "ipv4"
  location    = var.location
  auto_delete = false
  labels      = local.labels
}

resource "hcloud_primary_ip" "v6" {
  name        = "${var.name}-v6"
  type        = "ipv6"
  location    = var.location
  auto_delete = false
  labels      = local.labels
}

resource "hcloud_firewall" "vpn" {
  name   = "${var.name}-vpn"
  labels = local.labels

  rule {
    description = "WireGuard"
    direction   = "in"
    protocol    = "udp"
    port        = tostring(var.wg_port)
    source_ips  = ["0.0.0.0/0", "::/0"]
  }

  rule {
    description = "ping"
    direction   = "in"
    protocol    = "icmp"
    source_ips  = ["0.0.0.0/0", "::/0"]
  }

  dynamic "rule" {
    for_each = setproduct(var.forward_ports, ["tcp", "udp"])
    content {
      description = "forwarded to a WireGuard peer"
      direction   = "in"
      protocol    = rule.value[1]
      port        = tostring(rule.value[0])
      source_ips  = ["0.0.0.0/0", "::/0"]
    }
  }

  dynamic "rule" {
    for_each = var.allow_install_ssh ? [1] : []
    content {
      description = "nixos-anywhere install only"
      direction   = "in"
      protocol    = "tcp"
      port        = "22"
      source_ips  = ["0.0.0.0/0", "::/0"]
    }
  }
}

resource "hcloud_server" "vpn" {
  name         = var.name
  server_type  = var.server_type
  image        = var.image
  location     = var.location
  ssh_keys     = [for k in hcloud_ssh_key.install : k.id]
  firewall_ids = [hcloud_firewall.vpn.id]
  labels       = local.labels

  public_net {
    ipv4_enabled = true
    ipv4         = hcloud_primary_ip.v4.id
    ipv6_enabled = true
    ipv6         = hcloud_primary_ip.v6.id
  }

  lifecycle {
    # After nixos-anywhere the box is managed by `just deploy`.
    ignore_changes = [image, ssh_keys]
  }
}
