{...}: {
  # GitLab runner for the RouteLab monorepo's CI (its docs/ci.md, "The
  # butternut runner"). GitLab stays the authority: it triggers pipelines and
  # gates merges; this host only executes jobs. Enabled by importing the
  # feature (butternut only).
  #
  # Two runners, one job at a time between them (`concurrent = 1`):
  #
  #   butternut          project runner, NOT protected (merge-request code runs
  #                      here, agent-written included), untagged jobs + tag
  #                      `butternut`. Unprivileged containers, no Docker socket,
  #                      no host paths: only Docker volumes.
  #   butternut-trusted  OFF unless preferences.gitlab-runner.trusted.enable.
  #                      Protected refs only (main, release tags), tag
  #                      `butternut-trusted`, runs no untagged jobs. Its job
  #                      containers are unprivileged too; only `docker:*-dind`
  #                      SERVICE containers get privileged mode, for the jobs
  #                      that build images (`ci-image`, `release`). Only code
  #                      already merged into a protected ref runs there.
  #
  # Tokens: runners are created in GitLab with `POST /user/runners` and their
  # authentication tokens stored with sops by the owner:
  #   bash scripts/gitlab-runner/store-token.sh [--trusted]
  # -> secrets/<host>/gitlab-runner.yaml (keys `token`, `trusted_token`). Tags,
  # run-untagged and protection are runner settings in GitLab (set by that
  # script), not here: with authentication tokens `gitlab-runner register`
  # ignores them.
  #
  # Isolation:
  # - Jobs and their services join the `gitlab-ci` Docker network (bridge
  #   br-gitlab-ci), which reaches the public internet only: no LAN, tailnet,
  #   other Docker networks (the owner's compose stacks) or the host itself.
  # - Persistent state is Docker volumes the runner names per protection
  #   (runner >= 18.4 appends `-protected` for protected refs), so merge-request
  #   jobs never share /builds, /cache or /ci-cache with main's jobs.
  # - Every CI container sits in gitlab-ci.slice: 12 GB and 12 cores in total,
  #   so agents and the desktop keep room (30 GB, 20 cores).
  flake.nixosModules.gitlab-runner = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.gitlab-runner;
    host = config.networking.hostName;
    secretRel = "secrets/${host}/gitlab-runner.yaml";
    sopsFile = ../../.. + "/${secretRel}";
    haveSecret = builtins.pathExists sopsFile;

    network = "gitlab-ci";
    bridge = "br-gitlab-ci";
    subnet = "10.213.0.0/24";
    slice = "gitlab-ci.slice";
    # Destinations CI containers never reach (as untrusted-browser's guest).
    blocked = [
      "0.0.0.0/8"
      "10.0.0.0/8"
      "100.64.0.0/10" # the tailnet
      "127.0.0.0/8"
      "169.254.0.0/16"
      "172.16.0.0/12" # other Docker networks
      "192.0.0.0/24"
      "192.168.0.0/16" # the LAN
      "198.18.0.0/15"
      "224.0.0.0/4"
      "240.0.0.0/4"
    ];

    envTemplate = key: {
      content = ''
        CI_SERVER_URL=https://gitlab.com
        CI_SERVER_TOKEN=${config.sops.placeholder.${key}}
      '';
      owner = "root";
      mode = "0400";
      restartUnits = ["gitlab-runner.service"];
    };

    flag = name: value: "--${name} ${lib.escapeShellArg value}";

    # Shared by both runners. Changing any of it re-registers the runner on the
    # next switch (the module hashes the service into the runner's name).
    common = {
      executor = "docker";
      # Jobs name their image (the CI image, docker:28-cli); this is a fallback.
      dockerImage = "alpine:3";
      dockerPullPolicy = "if-not-present";
      # Anonymous paths: per-protection Docker volumes, kept between jobs.
      # /builds keeps the clone and node_modules (GIT_CLEAN_FLAGS keeps them),
      # /ci-cache the pnpm store and turbo cache. "Per protection" holds only
      # with the project's "separate caches for protected branches" ON: the
      # runner also marks a job protected when one of its `cache:` keys ends
      # in `-protected`, and only GitLab's `-non_protected` suffix on
      # unprotected refs' keys stops a merge request claiming main's volumes
      # (routelab ci/scripts/gitlab-setup.sh sets ci_separated_caches=true).
      dockerVolumes = ["/builds" "/cache" "/ci-cache"];
      environmentVariables = {
        PNPM_STORE_DIR = "/ci-cache/pnpm-store";
        TURBO_CACHE_DIR = "/ci-cache/turbo";
      };
      registrationFlags = [
        (flag "docker-network-mode" network)
        (flag "docker-cgroup-parent" slice)
        (flag "docker-service-cgroup-parent" slice)
        (flag "docker-memory" "10g")
        (flag "docker-memory-swap" "10g")
        (flag "docker-cpus" "8")
        (flag "docker-shm-size" "536870912")
        # Public resolvers: the host's (MagicDNS, the LAN router) are behind
        # the egress filter, and Docker's embedded DNS forwards from the
        # container's namespace.
        (flag "docker-dns" "1.1.1.1")
        (flag "docker-dns" "9.9.9.9")
        # No raw sockets (ARP/source spoofing on the bridge).
        (flag "docker-cap-drop" "NET_RAW")
        (flag "docker-security-opt" "no-new-privileges:true")
      ];
    };
  in {
    options.preferences.gitlab-runner.trusted.enable = lib.mkEnableOption ''
      the protected-refs runner `butternut-trusted` (privileged docker:*-dind
      services only). Needs `trusted_token` in ${secretRel}
      (scripts/gitlab-runner/store-token.sh --trusted) and the pipeline
      routing its Docker jobs to the tag `butternut-trusted`
    '';

    config = lib.mkMerge [
      {
        warnings = lib.optional (!haveSecret) ''
          gitlab-runner: ${secretRel} is missing (or not git-added), so no runner is configured.
          Create it with: bash scripts/gitlab-runner/store-token.sh
        '';
      }
      (lib.mkIf haveSecret {
        sops.secrets."gitlab-runner-token" = {
          inherit sopsFile;
          key = "token";
          restartUnits = ["gitlab-runner.service"];
        };
        sops.secrets."gitlab-runner-trusted-token" = lib.mkIf cfg.trusted.enable {
          inherit sopsFile;
          key = "trusted_token";
          restartUnits = ["gitlab-runner.service"];
        };
        sops.templates."gitlab-runner-butternut.env" = envTemplate "gitlab-runner-token";
        sops.templates."gitlab-runner-trusted.env" =
          lib.mkIf cfg.trusted.enable (envTemplate "gitlab-runner-trusted-token");

        services.gitlab-runner = {
          enable = true;
          gracefulTermination = true;
          gracefulTimeout = "10min";
          settings = {
            concurrent = 1;
            check_interval = 3;
          };
          services =
            {
              butternut =
                common
                // {
                  description = "butternut";
                  authenticationTokenConfigFile = config.sops.templates."gitlab-runner-butternut.env".path;
                  registrationFlags =
                    common.registrationFlags
                    ++ [
                      (flag "docker-services-security-opt" "no-new-privileges:true")
                      # Services here are databases (PostGIS for test-db, gql-schema).
                      (flag "docker-service-memory" "3g")
                      (flag "docker-service-memory-swap" "3g")
                      (flag "docker-service-cpus" "2")
                      (flag "docker-services-limit" "2")
                    ];
                };
            }
            // lib.optionalAttrs cfg.trusted.enable {
              butternut-trusted =
                common
                // {
                  description = "butternut-trusted";
                  # dind's TLS client certificates, shared with the job (.docker
                  # in routelab ci/rules.yml reads /certs/client).
                  dockerVolumes = common.dockerVolumes ++ ["/certs/client"];
                  authenticationTokenConfigFile = config.sops.templates."gitlab-runner-trusted.env".path;
                  registrationFlags =
                    common.registrationFlags
                    ++ [
                      # Privileged services, and only Docker-in-Docker images.
                      # The job container stays unprivileged, but it drives
                      # that daemon, so a job here is root on butternut in
                      # effect: only merged code on protected refs may run here
                      # (protect `v*` tags, Maintainers only, before enabling).
                      (flag "docker-services_privileged" "true")
                      (flag "docker-allowed-privileged-services" "docker:*-dind")
                      (flag "docker-service-memory" "6g")
                      (flag "docker-service-memory-swap" "6g")
                      (flag "docker-service-cpus" "4")
                      (flag "docker-services-limit" "2")
                    ];
                };
            };
        };

        # Every CI container (jobs and services) is capped as a whole.
        systemd.slices.gitlab-ci = {
          description = "GitLab CI job containers";
          sliceConfig = {
            MemoryHigh = "11G";
            MemoryMax = "12G";
            CPUQuota = "1200%";
            TasksMax = 8192;
          };
        };

        # The jobs' network, created before the runner starts.
        systemd.services.gitlab-runner-network = {
          description = "Docker network for GitLab CI jobs";
          after = ["docker.service"];
          requires = ["docker.service"];
          before = ["gitlab-runner.service"];
          requiredBy = ["gitlab-runner.service"];
          path = [config.virtualisation.docker.package];
          serviceConfig = {
            Type = "oneshot";
            RemainAfterExit = true;
          };
          # An existing network must be ours: the egress filter keys on the
          # bridge name. The label tells the owner what it is.
          script = ''
            if docker network inspect ${network} >/dev/null 2>&1; then
              got=$(docker network inspect -f '{{index .Options "com.docker.network.bridge.name"}} {{range .IPAM.Config}}{{.Subnet}}{{end}}' ${network})
              if [ "$got" != "${bridge} ${subnet}" ]; then
                echo "network ${network} is '$got', expected '${bridge} ${subnet}': remove it (docker network rm ${network})" >&2
                exit 1
              fi
            else
              docker network create --driver bridge --subnet ${subnet} \
                --label org.nixconf.purpose=gitlab-runner \
                -o com.docker.network.bridge.name=${bridge} ${network}
            fi
          '';
        };

        # Egress: public internet only. Raw PREROUTING sees every packet from
        # the bridge (container to container too, via br_netfilter) before
        # Docker's DNAT, so the host's own addresses (the gateway, ports the
        # owner publishes) are dropped first, then the subnet is let through.
        # A blanket DROP holds while the chain is rebuilt on a firewall reload.
        # iptables backend (nftables off).
        networking.firewall.extraCommands = ''
          iptables -w -t raw -I PREROUTING -i ${bridge} -j DROP
          iptables -w -t raw -N gitlab-ci-pre 2>/dev/null || iptables -w -t raw -F gitlab-ci-pre
          iptables -w -t raw -D PREROUTING -i ${bridge} -j gitlab-ci-pre 2>/dev/null || true
          iptables -w -t raw -I PREROUTING -i ${bridge} -j gitlab-ci-pre
          iptables -w -t raw -A gitlab-ci-pre -m addrtype --dst-type LOCAL -j DROP
          iptables -w -t raw -A gitlab-ci-pre -d ${subnet} -j RETURN
          for net in ${toString blocked}; do
            iptables -w -t raw -A gitlab-ci-pre -d "$net" -j DROP
          done
          while iptables -w -t raw -D PREROUTING -i ${bridge} -j DROP 2>/dev/null; do :; done
          ip6tables -w -t raw -D PREROUTING -i ${bridge} -j DROP 2>/dev/null || true
          ip6tables -w -t raw -I PREROUTING -i ${bridge} -j DROP
          # The host's own services, on the bridge's gateway address.
          iptables -w -D nixos-fw -i ${bridge} -j DROP 2>/dev/null || true
          iptables -w -I nixos-fw -i ${bridge} -j DROP
        '';
        networking.firewall.extraStopCommands = ''
          while iptables -w -t raw -D PREROUTING -i ${bridge} -j DROP 2>/dev/null; do :; done
          iptables -w -t raw -D PREROUTING -i ${bridge} -j gitlab-ci-pre 2>/dev/null || true
          ip6tables -w -t raw -D PREROUTING -i ${bridge} -j DROP 2>/dev/null || true
          iptables -w -D nixos-fw -i ${bridge} -j DROP 2>/dev/null || true
        '';

        # Cleanup, weekly: the runner's own stopped containers and networks
        # (`clear-docker-cache prune` filters on the runner's label), CI images
        # but the two newest, helper images of older runner
        # versions. The cache volumes stay; they are dropped only when the
        # disk runs low (below 100 GB free). The owner's own images,
        # containers and volumes are not touched.
        systemd.services.gitlab-runner-cleanup = {
          description = "Prune GitLab CI images and, when the disk is low, its volumes";
          after = ["docker.service"];
          requires = ["docker.service"];
          path = [config.virtualisation.docker.package pkgs.coreutils pkgs.gnugrep pkgs.findutils];
          serviceConfig.Type = "oneshot";
          startAt = "weekly";
          script = let
            runner = config.services.gitlab-runner.package;
          in ''
            ${runner}/bin/clear-docker-cache prune
            docker image ls registry.gitlab.com/transportforcairo/software/route-lab/routelab-monorepo/ci \
              --format '{{.CreatedAt}}\t{{.Repository}}:{{.Tag}}' |
              sort -r | tail -n +3 | cut -f2 | xargs -r docker image rm || true
            docker image ls --format '{{.Repository}}:{{.Tag}}' |
              grep -E 'gitlab-runner-helper:' | grep -v -F 'v${runner.version}' |
              xargs -r docker image rm || true
            free_kb=$(df --output=avail /var/lib/docker | tail -1)
            if [ "$free_kb" -lt $((100 * 1024 * 1024)) ]; then
              echo "low disk ($((free_kb / 1024 / 1024)) GB free): dropping the runner's cache volumes"
              ${runner}/bin/clear-docker-cache prune-volumes
            fi
          '';
        };
      })
    ];
  };
}
