# Printed to your terminal only; never commit them (public repo).
output "ipv4" {
  description = "WireGuard Endpoint host and nixos-anywhere target."
  value       = hcloud_primary_ip.v4.ip_address
}

output "ipv6_network" {
  value = hcloud_primary_ip.v6.ip_network
}

output "server_id" {
  value = hcloud_server.vpn.id
}
