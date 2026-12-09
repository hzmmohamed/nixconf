{self, ...}: {
  # ntfy push server for agent "done / needs input" notifications, reachable
  # over Tailscale only: it listens on every interface, but no firewall port
  # is opened, so only tailscale0 (a trusted interface, features/tailscale.nix)
  # gets in. The tailnet is the access boundary, so the topic is not a secret.
  #
  # Port and topic come from this host's registry service named "ntfy"
  # (hosts-registry.nix). agent-common derives `preferences.agents.ntfy.url`
  # from the same entry for every publisher (agent-notify, headless-boot,
  # headless-modes) and for the desktop listener (agent-ntfy-listen); the
  # phone gets it through fleet.json.
  flake.nixosModules.ntfy = {
    config,
    lib,
    ...
  }: let
    name = config.networking.hostName;
    host = self.hosts.${name} or {};
    service = lib.findFirst (s: s.name == "ntfy") null (host.services or []);
    port = toString service.port;
  in {
    assertions = [
      {
        assertion = service != null;
        message = "features/ntfy.nix: add a service named \"ntfy\" (port, path = /<topic>) to hosts.${name} in hosts-registry.nix.";
      }
    ];

    services.ntfy-sh = lib.mkIf (service != null) {
      enable = true;
      settings = {
        base-url = "http://${host.tailnetName or name}.${self.tailnet.domain}:${port}";
        listen-http = ":${port}";
        # Lets a listener that was offline (laptop asleep, phone in Doze)
        # fetch what it missed with `since=`.
        cache-duration = "12h";
      };
    };
  };
}
