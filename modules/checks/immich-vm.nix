# immich-vm: a NixOS VM running features/immich.nix with no Tailscale. Proves
# nixpkgs-unstable's Immich 3.x (module + package) comes up on 26.05's
# Postgres/VectorChord (DB migrations run on first start), listens on
# loopback only, applies the declarative settings (read back over the API),
# has no serve unit without Tailscale, and survives a server restart. Builds Immich + ML + Postgres: run it on butternut.
#   nix build --no-link -L .#checks.x86_64-linux.immich-vm
#
# immich-peacelily-config: eval-only, peacelily's wiring (Immich 3.x on 8444,
# externalDomain, serve unit, CUDA onnxruntime in the ML closure, GPU devices,
# the Photos launcher pointing there, butternut's pilot gone). Fails at eval,
# naming the condition.
{
  lib,
  self,
  ...
}: {
  perSystem = {pkgs, ...}: {
    checks.immich-peacelily-config = let
      c = self.nixosConfigurations.peacelily.config;
      im = c.services.immich;
      url = "https://peacelily.${self.tailnet.domain}:8444";
      # The python onnxruntime sits one level down (via onnx/rapidocr/…);
      # the CUDA build links cuda_cudart.
      ml = im.package.machine-learning;
      ort =
        lib.findFirst (p: lib.hasInfix "onnxruntime" (p.name or "")) null
        (lib.concatMap (p: [p] ++ p.propagatedBuildInputs or []) ml.passthru.dependencies);
      ortCuda = ort != null && lib.any (p: lib.hasInfix "cuda_cudart" (p.name or "")) ort.buildInputs;
      photosHost = lib.findFirst (n: lib.elem "photos" (self.hosts.${n}.roles or [])) null (lib.attrNames self.hosts);
    in
      assert lib.assertMsg im.enable "peacelily: services.immich.enable is not true";
      assert lib.assertMsg (lib.versions.major im.package.version == "3")
      "peacelily: Immich is ${im.package.version}, not 3.x";
      assert lib.assertMsg (c.preferences.immich.tailscaleServePort == 8444)
      "peacelily: preferences.immich.tailscaleServePort is not 8444 (443 is T3 Code)";
      assert lib.assertMsg (im.settings.server.externalDomain == url)
      "peacelily: server.externalDomain is not ${url}";
      assert lib.assertMsg (c.systemd.services ? immich-tailscale-serve)
      "peacelily: no immich-tailscale-serve unit";
      assert lib.assertMsg ortCuda "peacelily: Immich ML's onnxruntime is not the CUDA build";
      assert lib.assertMsg (lib.elem "char-nvidia-uvm" im.accelerationDevices)
      "peacelily: Immich units can't see the NVIDIA devices";
      assert lib.assertMsg (!self.nixosConfigurations.butternut.config.services.immich.enable)
      "butternut: Immich still enabled (the pilot moved to peacelily)";
      assert lib.assertMsg (photosHost == "peacelily")
      "hosts-registry: the `photos` role (Photos launcher target) is on ${toString photosHost}, not peacelily";
        pkgs.runCommand "immich-peacelily-config" {} "echo ok > $out";

    checks.immich-vm = pkgs.testers.runNixOSTest {
      name = "immich-vm";
      nodes.machine = {pkgs, ...}: {
        imports = [self.nixosModules.immich];
        virtualisation = {
          memorySize = 4096;
          diskSize = 8192;
        };
        environment.systemPackages = [pkgs.curl];
      };
      testScript = ''
        import json

        machine.wait_for_unit("immich-server.service")
        machine.wait_for_open_port(2283)
        v = json.loads(machine.succeed("curl -sf http://127.0.0.1:2283/api/server/version"))
        assert v["major"] == 3, v
        machine.succeed("curl -sf http://127.0.0.1:2283/api/server/ping | grep -q pong")
        machine.fail("ss -ltn | grep -q '0.0.0.0:2283'")  # loopback only

        # Settings file applied: Immich only warns on unknown keys, so read the
        # effective config back over the API (admin token needed).
        api = "http://127.0.0.1:2283/api"
        creds = '{"email":"admin@example.com","password":"test-password","name":"Admin"}'
        machine.succeed(f"curl -sf -H 'Content-Type: application/json' -d '{creds}' {api}/auth/admin-sign-up")
        tok = json.loads(machine.succeed(
            f"curl -sf -H 'Content-Type: application/json' "
            f"-d '{{\"email\":\"admin@example.com\",\"password\":\"test-password\"}}' {api}/auth/login"
        ))["accessToken"]
        # /admin/config replaces /system-config (deprecated in 3.2); same DTO.
        c = json.loads(machine.succeed(f"curl -sf -H 'Authorization: Bearer {tok}' {api}/admin/config"))
        assert c["storageTemplate"]["enabled"] is True, c["storageTemplate"]
        assert c["storageTemplate"]["template"] == "{{y}}/{{y}}-{{MM}}-{{dd}}/{{filename}}", c["storageTemplate"]
        assert c["backup"]["database"]["enabled"] is True, c["backup"]
        assert c["backup"]["database"]["cronExpression"] == "0 02 * * *", c["backup"]
        assert c["backup"]["database"]["keepLastAmount"] == 14, c["backup"]
        assert c["newVersionCheck"]["enabled"] is False, c["newVersionCheck"]
        assert c["server"]["externalDomain"] == "https://machine.${self.tailnet.domain}", c["server"]
        assert c["machineLearning"]["urls"] == ["http://localhost:3003"], c["machineLearning"]["urls"]
        assert c["map"]["lightStyle"] == "https://tiles.openfreemap.org/styles/liberty", c["map"]
        assert c["map"]["darkStyle"] == "https://tiles.openfreemap.org/styles/dark", c["map"]

        # No Tailscale on this node: no serve unit.
        machine.fail("systemctl cat immich-tailscale-serve.service")

        # Comes back after a restart.
        machine.succeed("systemctl restart immich-server.service")
        machine.wait_for_open_port(2283)
        machine.succeed("curl -sf http://127.0.0.1:2283/api/server/ping | grep -q pong")
      '';
    };
  };
}
