{inputs, ...}: {
  flake.nixosModules.extra_hjem = {config, ...}: let
    user = config.preferences.user.name;
  in {
    imports = [
      inputs.home-manager.nixosModules.home-manager
      inputs.catppuccin.nixosModules.catppuccin
    ];

    # catppuccin/nix is moving to `autoEnable`-driven port enrollment where
    # `catppuccin.enable` becomes a global toggle. Pin autoEnable to our current
    # `enable` value (false) so theming stays driven by explicit per-port options.
    catppuccin.autoEnable = false;

    home-manager = {
      useGlobalPkgs = true;
      useUserPackages = true;
      backupFileExtension = "backup";

      users.${user} = {lib, ...}: {
        imports = [inputs.catppuccin.homeModules.catppuccin];

        catppuccin.autoEnable = false;

        home = {
          username = user;
          homeDirectory = "/home/${user}";
          stateVersion = config.system.stateVersion;

          # At boot, home-manager-<user>.service runs `dconf load` on a private
          # dbus-run-session bus. GIO then dbus-activates gvfsd there, which
          # mounts gvfsd-fuse at ~/.gvfs (no XDG_RUNTIME_DIR yet) and dies with
          # the bus, leaving a dead FUSE mount: Thunar fails on $HOME with
          # "Error when getting information for file ~/.gvfs: Connection
          # refused". dconf needs no gvfs, so keep GIO on the local VFS.
          activation = {
            dconfLocalVfs = lib.hm.dag.entryBefore ["dconfSettings"] "export GIO_USE_VFS=local";
            dconfLocalVfsEnd = lib.hm.dag.entryAfter ["dconfSettings"] "unset GIO_USE_VFS";
          };
        };
      };
    };
  };
}
