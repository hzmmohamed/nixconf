{inputs, ...}: {
  flake.nixosModules.ai-server = {
    pkgs,
    lib,
    config,
    ...
  }: let
    cfg = config.preferences.ai-server;
    tailscaleIf = config.services.tailscale.interfaceName;
    librechatSecrets = ../../.. + "/secrets/${config.networking.hostName}/librechat.yaml";

    # CUDA build of llama.cpp (docs/plans/2026-11-24-peacelily-bring-up.md,
    # "CUDA package set"): nixpkgs with cudaSupport, so nothing else in the
    # system changes. Default config on purpose (no cudaCapabilities etc.):
    # any deviation changes the store paths and misses cache.nixos-cuda.org,
    # which builds exactly this.
    #
    # From input nixpkgs-llama (a pinned nixos-unstable rev), not the
    # system's 26.11: llama.cpp 1.2.0 instead of 1.0.0, for Inkling-2-Mini
    # (#32694, 1.1.0), Qwen4-35B-A3B (#33626, 1.1.1) and the Qwen3.5
    # tool-calls-in-thinking fix (#32271, 1.1.0). CUDA 13.5, as on 26.11,
    # which the 620 driver runs. MTP + --fit (#24117) was only partly fixed
    # (#28172 closed not_planned): no chat entry uses MTP. See
    # docs/plans/2026-11-29-local-ai-on-nixos.md.
    pkgsCuda = import inputs.nixpkgs-llama {
      inherit (pkgs.stdenv.hostPlatform) system;
      config = {
        allowUnfree = true;
        cudaSupport = true;
      };
    };
    #
    # Rebuilt (on peacelily, buildOnTarget) instead of substituted:
    #   - CPU: with GGML_NATIVE off and SOURCE_DATE_EPOCH set (every Nix
    #     build), ggml turns off every x86 extension, so the CPU backend ran
    #     baseline SSE: the 0.6B embedder prefilled ~120 tok/s on 6 cores.
    #     That path also computes the 35B's experts that --fit leaves in RAM.
    #     Turned on here: what the Core Ultra 5 245K (Arrow Lake) has, i.e.
    #     AVX2/FMA/F16C/BMI2 and AVX-VNNI, no AVX-512. Won't run on CPUs
    #     without them; ai-server is peacelily-only.
    #   - CUDA: sm_120 only (the RTX 5060 Ti; ggml's own Blackwell default
    #     is 120a-real) instead of all nine capabilities, to keep the build
    #     short. Only this derivation: pkgsCuda keeps the default
    #     capabilities, so torch, CTranslate2 etc. still substitute.
    llama-cpp-cuda = pkgsCuda.llama-cpp.overrideAttrs (old: {
      cmakeFlags =
        map (
          f:
            if lib.hasPrefix "-DCMAKE_CUDA_ARCHITECTURES:" f
            then lib.cmakeFeature "CMAKE_CUDA_ARCHITECTURES" "120a-real"
            else f
        )
        old.cmakeFlags
        ++ map (isa: lib.cmakeBool "GGML_${isa}" true) ["AVX" "AVX2" "FMA" "F16C" "BMI2" "AVX_VNNI"];
    });
    llama-server = lib.getExe' llama-cpp-cuda "llama-server";

    # One flag per list element, joined with spaces: rules out the
    # `--no-mmproj--ctx-size` class of bug. Fixed ports instead of llama-swap's
    # ${PORT} so Prometheus can scrape each llama-server's /metrics directly
    # (monitoring.nix reads the `proxy` URLs): only a loaded model answers,
    # and scraping never triggers a load. llama-server binds 127.0.0.1 (its
    # default host).
    mkModel = port: args: {
      cmd = lib.concatStringsSep " " ([llama-server] ++ args ++ ["--port ${toString port}" "--metrics"]);
      proxy = "http://127.0.0.1:${toString port}";
    };

    # Shared by the chat/coding models: tool calling needs the Jinja chat
    # template (default since llama.cpp b9190; explicit so a version bump can't
    # silently drop it). q8_0 KV halves the cache vs f16 at negligible quality cost.
    # `spec` replaces (not appends to) the n-gram drafting: repeated
    # --spec-type flags append.
    chatFlagsWith = {
      spec ? ["--spec-type ngram-simple"],
      cacheRam ? 1024,
      checkpoints ? 8,
    }:
      [
        "--jinja"
        "--flash-attn on"
        "--cache-type-k q8_0"
        "--cache-type-v q8_0"
        "--no-webui"
      ]
      ++ spec
      ++ [
        # Prompt cache in host RAM: the default (8 GiB per server, 32
        # checkpoints per slot) really fills, ~0.7 GB per long conversation
        # (9B: 7.2 GB after 8). Capped, it stayed ~2.1 GB with the same reuse
        # and speed (measured on peacelily 2026-11-29).
        "--cache-ram ${toString cacheRam}"
        "--ctx-checkpoints ${toString checkpoints}"
      ];
    chatFlags = chatFlagsWith {};

    # Qwen3.6-35B-A3B, shared by its plain and DFlash2 entries.
    qwen36Args = [
      "-hf unsloth/Qwen3.6-35B-A3B-GGUF:UD-IQ3_XXS"
      "--no-mmproj"
      "--ctx-size 65536"
      "--parallel 1"
      "--batch-size 2048"
      "--ubatch-size 512"
      "--threads 12"
      "--temp 0.6"
      "--top-p 0.95"
      "--top-k 20"
      "--min-p 0"
    ];

    # Resident models kept off the GPU, so the swapped chat model gets all of
    # it (35B-A3B: ~21 t/s beside the GPU residents, 99-131 t/s alone).
    # All three residents now (2027-01-01): the 4B was the last on the GPU.
    # Hiding the GPU (not just --gpu-layers 0) also skips the CUDA context
    # (128 MiB) and the large-batch offload. Measured on peacelily
    # 2026-11-29, SSE-only build: 20-50 ms per short query, ~120 tok/s bulk
    # at 6 threads; the AVX build above should be several times faster.
    onCpu = {
      ttl = 0;
      env = ["CUDA_VISIBLE_DEVICES="];
    };

    # Kept loaded beside whichever chat model is swapped in (~5 GB together):
    # embeddings + reranker for Qdrant search, and the title/summary model so
    # LibreChat and OpenCode titles don't evict the chat model.
    residentModels = ["qwen3-embedding:0.6b" "qwen3-reranker:0.6b" "qwen3.5:4b"];

    kokoroPython = pkgs.python313.withPackages (ps: [
      ps.kokoro
      # misaki (Kokoro's G2P) loads this spaCy model and, if missing, tries to
      # pip-install it at runtime: the service crash-looped without it.
      ps.spacy-models.en_core_web_sm
      ps.fastapi
      ps.uvicorn
      ps.soundfile
      ps.numpy
    ]);

    # A directory holding kokoro_server.py, for uvicorn's --app-dir.
    kokoroServer = pkgs.writeTextDir "kokoro_server.py" ''
      import io
      import numpy as np
      import soundfile as sf
      from fastapi import FastAPI, HTTPException
      from fastapi.responses import StreamingResponse
      from pydantic import BaseModel
      from kokoro import KPipeline

      app = FastAPI()

      # Load pipeline once at startup (on the CPU: torch is the CPU build)
      pipeline = KPipeline(lang_code="a")  # "a" = American English

      VOICES = [
        "af_heart", "af_bella", "af_nicole", "af_sarah", "af_sky",
        "am_adam", "am_michael", "am_echo",
        "bf_emma", "bf_isabella", "bm_george", "bm_daniel",
      ]

      class SpeechRequest(BaseModel):
        model: str = "kokoro"
        input: str
        voice: str = "af_heart"
        response_format: str = "wav"
        speed: float = 1.0

      @app.get("/v1/models")
      def list_models():
        return {"object": "list", "data": [{"id": "kokoro", "object": "model"}]}

      @app.post("/v1/audio/speech")
      def synthesize(req: SpeechRequest):
        if not req.input.strip():
          raise HTTPException(status_code=400, detail="input is empty")
        voice = req.voice if req.voice in VOICES else "af_heart"
        audio_chunks = []
        for _, _, audio in pipeline(req.input, voice=voice, speed=req.speed):
          audio_chunks.append(audio)
        if not audio_chunks:
          raise HTTPException(status_code=500, detail="synthesis produced no audio")
        samples = np.concatenate(audio_chunks)
        buf = io.BytesIO()
        sf.write(buf, samples, 24000, format="WAV")
        buf.seek(0)
        return StreamingResponse(buf, media_type="audio/wav")
    '';
  in {
    options.preferences.ai-server.qdrantApiKey.enable = lib.mkEnableOption ''
      a Qdrant API key from sops (secrets/<hostname>/qdrant.yaml, key
      `qdrant_api_key`; any long random string, e.g. `openssl rand -hex 32`).
      Clients then send it in the `api-key` header; the dashboard prompts for it'';

    config = {
      # Use prebuilt mongodb-ce instead of building mongodb from source
      nixpkgs.overlays = [
        (_final: prev: {
          mongodb = prev.mongodb-ce;
        })
      ];

      # --- llama-swap ---
      # OpenCode (agent-common.nix `llamaSwapUrl`) and ai-client reach this at
      # http://peacelily:9292/v1 over Tailscale (MagicDNS). It binds 0.0.0.0 so
      # the tailnet address works without knowing the Tailscale IP at eval time;
      # the firewall only admits 9292 on tailscale0 (see "Firewall" below).
      #
      # VRAM budget: RTX 5060 Ti 16 GB (docs/plans/2026-03-28-peacelily-ai-server-design.md).
      # The resident group stays loaded, all on the CPU (onCpu): title model,
      # embeddings and reranker. One chat model is swapped in and gets the
      # whole GPU.
      # Models OpenCode uses get --parallel 1 so one session owns the whole window
      # (concurrent requests queue instead of splitting the KV cache).
      services.llama-swap = {
        enable = true;
        # 26.11's 268 (Prometheus /metrics, peers, -validate).
        listenAddress = "0.0.0.0";
        port = 9292;
        openFirewall = false;
        settings = {
          healthCheckTimeout = 600;
          # Idle chat models unload after an hour (the old top-level `ttl` key
          # was silently ignored); the resident group sets ttl 0 (never).
          globalTTL = 3600;
          # No request or response bodies are kept: diary text goes through
          # this proxy (docs/plans/2027-01-01-diary-analysis-design.md §5.4a).
          # llama-swap 268, docs/config.example.yaml: captureBuffer is the MBs
          # of in-memory request/response captures, 0 disables (code default 5,
          # internal/config/load.go). This also turns off the UI's request
          # inspector for every model.
          captureBuffer = 0;
          # internal/config/config.go: off by default and read nowhere in 268;
          # pinned so a version that honours it stays off.
          logRequests = false;
          # Left at their defaults: logToStdout "proxy" (no upstream output in
          # the journal), no `store` (the activity log is in memory and holds
          # timings, token counts and an upstream error's message, not bodies;
          # internal/server/metrics.go; no setting turns it off).
          # Load the resident group first, so --fit sizes the chat models
          # around it instead of the small models failing to fit later.
          hooks.on_startup.preload = residentModels;

          models = {
            # Chat models leave out --gpu-layers so --fit (default on; it skips
            # placement when -ngl or --n-cpu-moe is set) fits them around the
            # resident group, offloading if VRAM runs short.
            #
            # OpenCode `qwen-coder`. 9B Q4 (~6.5 GB) + 64k q8_0 KV. Thinking off:
            # on llama.cpp b9190, Qwen3.5 tool calls made inside the thinking
            # block are dropped (#20837, fixed in 1.1.0 by #32271).
            "qwen3.5:9b-coding" = mkModel 8010 ([
                "-hf unsloth/Qwen3.5-9B-GGUF:UD-Q4_K_XL"
                "--alias qwen3.5:9b-coding"
                "--no-mmproj"
                "--ctx-size 65536"
                "--parallel 1"
                "--batch-size 4096"
                "--ubatch-size 1024"
                "--threads 14"
                "--reasoning off"
              ]
              ++ chatFlags);
            # The 9B chat entries keep the mmproj (photo captions, Arabic OCR).
            # `--reasoning` replaces the deprecated enable_thinking kwarg.
            "qwen3.5:9b" = mkModel 8011 ([
                "-hf unsloth/Qwen3.5-9B-GGUF:UD-Q4_K_XL"
                "--ctx-size 32768"
                "--batch-size 2048"
                "--ubatch-size 2048"
                "--threads 14"
                "--reasoning on"
              ]
              ++ chatFlags);
            "qwen3.5:9b-nothinker" = mkModel 8012 ([
                "-hf unsloth/Qwen3.5-9B-GGUF:UD-Q4_K_XL"
                "--ctx-size 32768"
                "--batch-size 2048"
                "--ubatch-size 2048"
                "--threads 14"
                "--reasoning off"
              ]
              ++ chatFlags);
            # diary-brain's analysis model (features/diary-brain.nix): the
            # GGUF of qwen3.5:9b-nothinker, unlisted so no other client picks
            # it, and nothing of one request kept for the next or on disk
            # (design 2027-01-01 §5.4a; checks.diary-llm-privacy):
            # --cache-ram 0 (no prompt cache in host RAM), --no-cache-prompt
            # (no reuse of the slot's previous prompt), no context checkpoints
            # (llama.cpp 1.2.0 takes 0: server-context.cpp makes none), no
            # n-gram drafting, no /slots endpoint (--no-slots: it shows a
            # slot's prompt; GET /props, which diary-brain reads for the
            # model's identity, stays), and the default log level, which never
            # prints prompts. One slot. Unloaded after 5 idle minutes (ttl),
            # not globalTTL's hour: it holds ~7 GB of VRAM the chat models want.
            "diary:9b" =
              mkModel 8019 ([
                  "-hf unsloth/Qwen3.5-9B-GGUF:UD-Q4_K_XL"
                  "--no-mmproj"
                  "--ctx-size 16384"
                  "--parallel 1"
                  "--batch-size 2048"
                  "--ubatch-size 2048"
                  "--threads 14"
                  "--reasoning off"
                  "--no-cache-prompt"
                  "--no-slots"
                ]
                ++ chatFlagsWith {
                  spec = [];
                  cacheRam = 0;
                  checkpoints = 0;
                })
              // {
                unlisted = true;
                ttl = 300;
              };
            # OpenCode `qwen-moe`, LibreChat's large model. Qwen3.6-35B-A3B
            # (2026-04) replaces Qwen3.5-35B-A3B at the same size: SWE-bench
            # Verified 73.4 vs 70.0, Terminal-Bench 2.0 51.5 vs 40.5 (model card).
            # UD-IQ3_XXS (13.2 GB), not Q4_K_XL (22.9 GB): peacelily has 16 GB
            # of RAM, and --fit puts whatever misses VRAM in RAM (mmap'd), so Q4
            # would page experts from NVMe. With the resident group beside it,
            # ~2-4 GB of experts landed in RAM while the 4B sat on the GPU; with
            # the residents all on the CPU it should fit whole (a 5060 Ti owner:
            # 89-93 t/s at 64k, 12.9-13.9 GB [single];
            # docs/plans/2027-01-01-local-ai-update.md). No MTP: with experts on
            # the CPU it measured -2% on code, and MTP + --fit crashes
            # (#24117/#28172). docs/plans/2026-11-29-peacelily-16gb-ram.md.
            # Sampling: the card's thinking / precise-coding preset.
            "qwen3.6:35b-a3b" = mkModel 8013 (qwen36Args ++ chatFlags);
            # A/B against the entry above (scripts/peacelily-draft-ab.sh); not
            # in LibreChat or OpenCode until it wins. DFlash2 drafter (Apache
            # 2.0, 2026-12-20): the card measured 1.51x with this full-vocabulary
            # file on a larger GPU; it is the variant with less VRAM (+~1.2 GB).
            # Flags as on the card: n-max 7, p-min 0, greedy drafting (its
            # probabilistic mode cut the gain to 1.18x). If VRAM runs short,
            # --fit spills experts again and the draft stops paying.
            "qwen3.6:35b-a3b-dflash2" = mkModel 8018 (qwen36Args
              ++ [
                "-hfd oneiron-dev/Qwen3.6-35B-A3B-DFlash2-GGUF"
                "-md qwen3.6-35b-a3b-dflash2-opqspec-Q4_0_D2.gguf"
              ]
              ++ chatFlagsWith {
                spec = [
                  "--spec-type draft-dflash2"
                  "--spec-draft-n-max 7"
                  "--spec-draft-p-min 0"
                ];
              });
            # OpenCode `qwen4-35b-a3b`: trial of plan row 5
            # (docs/plans/2027-01-01-local-ai-update.md), beside the Qwen3.6
            # entry until it is measured. Qwen4-35B-A3B (2026-12-03, Apache
            # 2.0): 35B / 3B active plus a 20B n-gram embedding table. Every
            # Unsloth quant is two shards, the second the 11.5 GB n-gram table.
            # UD-IQ2_XXS (12.4 GB transformer shard) fits the GPU like the
            # Qwen3.6 IQ3_XXS; the table stays on NVMe, read on demand
            # (--lazy-mode on, needs mmap; -ot keeps it off the GPU), so it
            # doesn't crowd the 16 GB of RAM. Sampling: the card's thinking
            # preset (temp 1.0). Same 64k context as the Qwen3.6 entry, for
            # like-for-like comparison. Not measured on peacelily yet.
            "qwen4:35b-a3b" = mkModel 8020 ([
                "-hf unsloth/Qwen4-35B-A3B-GGUF:UD-IQ2_XXS"
                "--no-mmproj"
                "--load-mode mmap"
                "--lazy-mode on"
                "-ot per_layer_token_embd=CPU"
                "--ctx-size 65536"
                "--parallel 1"
                "--batch-size 2048"
                "--ubatch-size 512"
                "--threads 12"
                "--temp 1.0"
                "--top-p 0.95"
                "--top-k 20"
                "--min-p 0"
              ]
              ++ chatFlags);
            # OpenCode `inkling-2-mini`. Inkling-2-Mini (Thinking Machines,
            # 2026-11-20, Apache 2.0): 26.2B MoE, 3.4B active, middle layers
            # looped 3x (~5.4B effective per token). Card: SWE-bench Verified
            # 79.2 (bash only) vs Qwen3.6-35B-A3B's 73.4 [vendor]; weaker
            # outside English, so the Arabic work stays on Qwen.
            # UD-IQ3_XXS (11.7 GB): fits the GPU whole now that the residents are
            # all on the CPU.
            # Not measured on peacelily yet. The card warns of long reasoning
            # loops and recommends an output cap: --n-predict.
            "inkling-2-mini" = mkModel 8017 ([
                "-hf unsloth/Inkling-2-Mini-GGUF:UD-IQ3_XXS"
                "--no-mmproj"
                "--ctx-size 65536"
                "--parallel 1"
                "--batch-size 2048"
                "--ubatch-size 512"
                "--threads 12"
                "--n-predict 32768"
              ]
              ++ chatFlags);
            # Resident (see residentModels): ttl 0 overrides globalTTL.
            # OpenCode `qwen-small` (titles, summaries) and LibreChat titles.
            # Q4_K_M (2.7 GB) instead of Q8_0 to keep the resident set small.
            # 8k, one slot, ubatch 512. On the CPU since 2027-01-01: on the GPU
            # its ~3.6 GB pushed 2-4 GB of the 35B's experts into RAM (~21 t/s
            # instead of ~90). Titles are short, so CPU decode speed is enough.
            # Watch for the CPU-backend crash #36423 (reported for this model
            # at -ngl 0).
            "qwen3.5:4b" =
              mkModel 8014 ([
                  "-hf unsloth/Qwen3.5-4B-GGUF:Q4_K_M"
                  "--no-mmproj"
                  "--ctx-size 8192"
                  "--parallel 1"
                  "--batch-size 512"
                  "--ubatch-size 512"
                  "--threads 6"
                  "--reasoning off"
                ]
                ++ chatFlagsWith {
                  cacheRam = 512;
                  checkpoints = 4;
                })
              // onCpu;
            # Replaces embeddinggemma-300M (2k context): 32k context, Arabic
            # incl. Egyptian on the card. Last-token pooling (also the GGUF's
            # default). Changing the embedder means re-embedding: switch before
            # any Qdrant collection is filled. Each input must fit one ubatch
            # (1024 tokens: chunk diary text below that). On the CPU (onCpu),
            # ~1.8 GB of RAM; on the GPU this sizing took 1.6 GB of VRAM.
            # Diary text goes through it (diary-brain's index): no prompt cache
            # (--cache-ram 0) and no /slots endpoint, as for diary:9b.
            "qwen3-embedding:0.6b" =
              mkModel 8015 [
                "-hf Qwen/Qwen3-Embedding-0.6B-GGUF:Q8_0"
                "--embeddings"
                "--pooling last"
                "--ctx-size 4096"
                "--parallel 2"
                "--batch-size 1024"
                "--ubatch-size 1024"
                "--threads 6"
                "--cache-ram 0"
                "--no-slots"
              ]
              // onCpu;
            # /v1/rerank for search results. ggml-org's conversion carries the
            # rank pooling, classifier labels and rerank template; --reranking
            # implies --embeddings. Query + document must fit one ubatch (1024
            # tokens). Sized like the embedder, also on the CPU.
            "qwen3-reranker:0.6b" =
              mkModel 8016 [
                "-hf ggml-org/Qwen3-Reranker-0.6B-Q8_0-GGUF"
                "--reranking"
                "--ctx-size 4096"
                "--parallel 2"
                "--batch-size 1024"
                "--ubatch-size 1024"
                "--threads 6"
                "--cache-ram 0"
              ]
              // onCpu;
          };

          groups = {
            resident = {
              persistent = true;
              swap = false;
              exclusive = false;
              members = residentModels;
            };
          };
        };
      };

      systemd.services.llama-swap = {
        # The startup preload fetches models with -hf: without the network
        # up, every resident model failed to start at boot (2026-11-29).
        wants = ["network-online.target"];
        after = ["network-online.target"];
        # HF model downloads. The 26.11 module derives XDG_CACHE_HOME and
        # LLAMA_CACHE from CacheDirectory; keep the pre-26.11 directory so
        # models already downloaded on peacelily stay put.
        serviceConfig.CacheDirectory = lib.mkForce "llama.cpp";
      };

      # No speech-to-text here: Pollen/Grove and the dictate clients transcribe
      # on the device or on butternut's dictation-server, and nothing used the
      # Wyoming STT/TTS/wake-word servers (no Home Assistant), so they're gone
      # and their VRAM goes to the models.

      # --- Kokoro TTS (OpenAI-compatible /v1/audio/speech) ---
      # LibreChat's read-aloud. On the CPU: the 82M model is fast enough there,
      # and the GPU stays for llama-swap (CPU torch, from cache.nixos.org).
      systemd.services.kokoro-tts = {
        description = "Kokoro TTS server";
        # KPipeline fetches its weights from Hugging Face at startup.
        wants = ["network-online.target"];
        after = ["network-online.target"];
        wantedBy = ["multi-user.target"];
        environment = {
          # HF model cache
          XDG_CACHE_HOME = "/var/cache/kokoro-tts";
          # Leave most cores to llama.cpp's CPU-side experts.
          OMP_NUM_THREADS = "4";
        };
        serviceConfig = {
          Type = "simple";
          ExecStart = "${kokoroPython}/bin/uvicorn --app-dir ${kokoroServer} kokoro_server:app --host 127.0.0.1 --port 8880";
          Restart = "on-failure";
          RestartSec = 10;
          CacheDirectory = "kokoro-tts";
          CPUWeight = 50;
        };
      };

      # --- Qdrant Vector Database ---
      # 0.0.0.0 for the dashboard bookmark (ai-client.nix); the firewall admits
      # 6333 on tailscale0 only. The API key comes from the environment
      # (QDRANT__SERVICE__API_KEY) so it never lands in the world-readable
      # store config.
      services.qdrant = {
        enable = true;
        settings = {
          storage = {
            storage_path = "/var/lib/qdrant/storage";
            snapshots_path = "/var/lib/qdrant/snapshots";
          };
          service = {
            host = "0.0.0.0";
            http_port = 6333;
          };
          telemetry_disabled = true;
        };
      };

      sops.secrets."qdrant_api_key" = lib.mkIf cfg.qdrantApiKey.enable {
        sopsFile = ../../.. + "/secrets/${config.networking.hostName}/qdrant.yaml";
      };
      sops.templates."qdrant.env" = lib.mkIf cfg.qdrantApiKey.enable {
        content = ''
          QDRANT__SERVICE__API_KEY=${config.sops.placeholder."qdrant_api_key"}
        '';
      };
      # Read by systemd (as root) before DynamicUser drops privileges.
      systemd.services.qdrant.serviceConfig.EnvironmentFile =
        lib.mkIf cfg.qdrantApiKey.enable config.sops.templates."qdrant.env".path;

      # # --- SearXNG ---
      # services.searx = {
      #   enable = true;
      #   environmentFile = config.sops.secrets."searx_secret_key".path;
      #   settings = {
      #     server = {
      #       bind_address = "127.0.0.1";
      #       port = 8080;
      #       secret_key = "@SEARX_SECRET_KEY@";
      #     };
      #     search.formats = ["json"];
      #   };
      # };

      # sops.secrets."searx_secret_key" = {
      #   sopsFile = ../../../secrets/shared/ai-search.yaml;
      #   owner = "searx";
      # };

      # --- LibreChat secrets (secrets/<hostname>/librechat.yaml) ---
      sops.secrets."librechat_creds_key".sopsFile = librechatSecrets;
      sops.secrets."librechat_creds_iv".sopsFile = librechatSecrets;
      sops.secrets."librechat_jwt_secret".sopsFile = librechatSecrets;
      sops.secrets."librechat_jwt_refresh_secret".sopsFile = librechatSecrets;

      # WiredTiger's cache defaults to 50% of (RAM - 1 GB), ~7.4 GB of
      # peacelily's 16 GB; LibreChat's data is tiny.
      services.mongodb.extraConfig = ''
        storage.wiredTiger.engineConfig.cacheSizeGB: 0.5
      '';

      # --- LibreChat ---
      services.librechat = {
        enable = true;
        openFirewall = false; # handled in firewall below (upstream module has a bug with cfg.port)
        enableLocalDB = true;
        credentials = {
          CREDS_KEY = config.sops.secrets."librechat_creds_key".path;
          CREDS_IV = config.sops.secrets."librechat_creds_iv".path;
          JWT_SECRET = config.sops.secrets."librechat_jwt_secret".path;
          JWT_REFRESH_SECRET = config.sops.secrets."librechat_jwt_refresh_secret".path;
        };
        env = {
          HOST = "0.0.0.0"; # firewall: tailscale0 only
          # The module's enableLocalDB URI names no database, so LibreChat
          # writes to Mongo's `test` db (nixpkgs#563577; the fix PR closed
          # unmerged). Data an earlier deploy wrote stays in `test`.
          MONGO_URI = lib.mkForce "mongodb://localhost:27017/LibreChat";
          # Closed. To create the first account, deploy once with this set to
          # true, register, then set it back to false and redeploy.
          ALLOW_REGISTRATION = false;
          ALLOW_SOCIAL_LOGIN = false;
          # Conversation search needs Meilisearch (services.librechat.meilisearch,
          # plus a master key in sops); off until that exists.
          SEARCH = false;
        };
        settings = {
          version = "1.2.1";
          cache = true;
          speech = {
            tts = {
              openai = {
                url = "http://127.0.0.1:8880/v1/audio/speech";
                apiKey = "EMPTY";
                model = "kokoro";
                voices = ["af_heart" "af_bella" "af_nicole" "af_sarah" "am_adam" "am_michael" "bf_emma" "bm_george"];
              };
            };
            # No server-side STT (clients transcribe on the device).
            # LibreChat falls back to the browser's speech recognition
            # (docs/plans/2026-04-03-llama-server-features-guide.md, "STT").
          };
          endpoints = {
            custom = [
              {
                name = "peacelily";
                apiKey = "sk-no-key-required";
                baseURL = "http://localhost:9292/v1";
                models = {
                  default = [
                    "qwen3.5:9b"
                    "qwen3.5:9b-nothinker"
                    "qwen3.6:35b-a3b"
                    "inkling-2-mini"
                    "qwen3.5:4b"
                  ];
                };
                titleConvo = true;
                titleModel = "qwen3.5:4b";
                modelDisplayLabel = "Peacelily";
              }
            ];
          };
        };
      };

      # --- Firewall ---
      # Nothing on the global allow list: every service is tailnet-only.
      # tailscale0 is also in trustedInterfaces (tailscale.nix); this explicit
      # list documents what peacelily serves and survives dropping that.
      networking.firewall.interfaces.${tailscaleIf}.allowedTCPPorts = [
        9292 # llama-swap (OpenCode: http://peacelily:9292/v1)
        3080 # librechat
        6333 # qdrant (HTTP + dashboard)
      ];

      # --- Packages ---
      environment.systemPackages = [
        llama-cpp-cuda
      ];
    };
  };
}
