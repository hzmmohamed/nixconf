{...}: {
  flake.nixosModules.adb = {
    config,
    pkgs,
    ...
  }: {
    environment.systemPackages = [pkgs.android-tools];

    # systemd's uaccess rule only grants the ACL to the user on the active seat;
    # agent threads (T3) have no logind session, so they got "no permissions".
    users.groups.adbusers = {};
    users.users.${config.preferences.user.name}.extraGroups = ["adbusers"];
    services.udev.extraRules = ''
      SUBSYSTEM=="usb", ENV{ID_DEBUG_APPLIANCE}=="android", GROUP="adbusers", MODE="0660"
    '';
  };
}
