{
  # Hetzner Cloud x86: legacy BIOS boot. GPT with a BIOS-boot partition for
  # GRUB, plus an ESP so the same layout also boots under UEFI (the
  # nixos-anywhere Hetzner example). No LUKS: unattended reboots, and nothing
  # on the box is worth more than its sops-held WireGuard key.
  flake.diskoConfigurations.hostYarrow = {
    disko.devices.disk.main = {
      device = "/dev/sda";
      type = "disk";
      content = {
        type = "gpt";
        partitions = {
          boot = {
            size = "1M";
            type = "EF02";
          };
          ESP = {
            size = "500M";
            type = "EF00";
            content = {
              type = "filesystem";
              format = "vfat";
              mountpoint = "/boot";
              mountOptions = ["umask=0077"];
            };
          };
          root = {
            size = "100%";
            content = {
              type = "filesystem";
              format = "ext4";
              mountpoint = "/";
            };
          };
        };
      };
    };
  };
}
