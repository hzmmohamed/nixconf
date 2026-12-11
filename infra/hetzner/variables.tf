variable "name" {
  description = "Host name: server name, tailnet name, NixOS hostName (modules/nixos/hosts/<name>)."
  type        = string
  default     = "yarrow"
}

variable "location" {
  description = "Hetzner location (nbg1, fsn1, hel1). EU locations include 20 TB of traffic."
  type        = string
  default     = "nbg1"
}

variable "server_type" {
  description = "x86 type (the fleet is x86_64 only). Check the current cheapest shared-vCPU type and price."
  type        = string
  default     = "cx23"
}

variable "image" {
  description = "Install base only: nixos-anywhere replaces it (kexec) on first install."
  type        = string
  default     = "debian-12"
}

variable "ssh_public_keys" {
  description = "Keys root may use on the install base (modules/ssh-keys.nix). Ignored after creation."
  type        = list(string)
}

variable "wg_port" {
  description = "WireGuard UDP port (preferences.vpn-exit.port)."
  type        = number
  default     = 51820
}

variable "forward_ports" {
  description = "Public ports DNATed to a WireGuard peer (TCP + UDP), e.g. [51413]. Must match the peers' forwardPorts."
  type        = list(number)
  default     = []
}

variable "allow_install_ssh" {
  description = "Open TCP 22 to the world for nixos-anywhere. true only while installing; sshd then lives on 7654 behind the tailnet."
  type        = bool
  default     = false
}
