{
  # Hetzner Cloud VM (KVM, virtio). Filesystems come from disko.nix.
  flake.nixosModules.hostYarrow = {modulesPath, ...}: {
    imports = ["${modulesPath}/profiles/qemu-guest.nix"];

    boot.initrd.availableKernelModules = ["ahci" "xhci_pci" "virtio_pci" "virtio_scsi" "sd_mod" "sr_mod"];
    nixpkgs.hostPlatform = "x86_64-linux";
  };
}
