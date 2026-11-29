# Local AI on NixOS: what peacelily takes now, and what waits for 26.11

2026-11-29. This companion to
[2026-11-29-local-ai-landscape.md](2026-11-29-local-ai-landscape.md)
covers the Nix side: which nixpkgs branch carries which part of the
inference stack, CUDA and caches for the RTX 5060 Ti (Blackwell, sm_120),
community flakes and configs, what NixOS Discourse is discussing, and the
exact llama.cpp + llama-swap settings. It ends with what changed on this
branch (commit `6aea625`), what was left out and why, and the checks to run
on peacelily after the deploy.

**Sources and labels.** Sources were read on 2026-11-29:
- GitHub (nixpkgs, llama.cpp at tag `b9190` and on master, llama-swap at
  v224/v268/v277)
- Hugging Face API listings, plus range reads of GGUF headers (metadata
  only, no model downloads)
- NixOS Discourse and the NixOS wiki

**(local)** marks something checked on 2026-11-29 against this flake's
locks with `nix eval`, narinfo probes or `llama-swap -validate`. These are
the locks: nixos-26.05 `0dc498b` (2026-11-22) and nixos-unstable
`2786a2a` (2026-11-21). **[single]** marks a claim that rests on one issue,
one post or one personal config. Nix blocks marked **PROPOSAL** have not
been applied.

**Bottom line.** For llama.cpp, nixos-26.05 is a capable base. Its b9190
(2026-05-16) already has MTP speculative decoding, `--fit` auto-placement,
`--reasoning` and rerank pooling, and its CUDA build is a
cache.nixos-cuda.org hit with sm_120 in the default capabilities. So the
branch keeps 26.05's llama.cpp, takes llama-swap 268 from unstable (pure
Go, no CUDA), and changes the model set: Qwen3.6-35B-A3B with its MTP head,
Qwen3-Embedding and Qwen3-Reranker, and a resident group so title calls
stop evicting the chat model. It also fixes two latent bugs: llama-swap was
ignoring `ttl`, and LibreChat was writing to Mongo's `test` database.
A stacked branch (`llama-cpp-1.1`) then takes llama.cpp 1.1.0 on 26.05's
own CUDA 12.9, built on peacelily for sm_120 only (see "Applied in the
`llama-cpp-1.1` branch").

The newer stack (llama.cpp 1.0/1.1, newer Whisper, a ≥615 driver for vLLM)
is blocked by one thing: the NVIDIA driver. Unstable's CUDA packages are
built with CUDA 13.5, and the 26.05 lock has no driver newer than
595.71.05 (local). That points to NixOS 26.11 as the next real step. Its
branch exists since 2026-11-28 and it ships driver 620.73.04, not a pile of
unstable overlays.

## Corrections to the landscape report

This round's primary-source checks overturn six points in the earlier
report:

1. **MTP head (wrong GGUF repo).** The earlier report said Qwen3.6-35B-A3B
   "ships MTP heads", and its sketch used
   `unsloth/Qwen3.6-35B-A3B-GGUF`. That repo's UD-Q4_K_XL has 40 blocks
   and **no `nextn_predict_layers` key, so it has no MTP head**. The head
   is in a separate repo, `unsloth/Qwen3.6-35B-A3B-MTP-GGUF` (created
   2026-05-11, squashed release 2026-05-18). Its header has 41 blocks and
   `nextn_predict_layers = 1`. The filenames are the same and the file is
   about 0.5 GB larger (22.85 GB)
   ([plain tree](https://huggingface.co/api/models/unsloth/Qwen3.6-35B-A3B-GGUF/tree/main),
   [MTP tree](https://huggingface.co/api/models/unsloth/Qwen3.6-35B-A3B-MTP-GGUF/tree/main)).
2. **Qwen3.8-27B quant names.** It has **no IQ3_M or Q3_K_M**. The 3-bit
   files are `UD-IQ3_XXS` (10.93 GB), `UD-IQ3_S` (12.04 GB) and
   `UD-Q3_K_XL` (13.15 GB), re-uploaded as "UD3.1" on 2026-11-10/12. The
   MTP head is a 1.37 GB sidecar, `MTP/mtp-Qwen3.8-27B-Q4_0.gguf`
   ([tree](https://huggingface.co/api/models/unsloth/Qwen3.8-27B-GGUF/tree/main)).
3. **Jais-3 needs a newer llama.cpp.** Its GGUF architecture is
   `k2-horizon`, which landed in
   [llama.cpp #29535](https://github.com/ggml-org/llama.cpp/pull/29535) on
   2026-10-06, 2,264 commits after b9190. **b9190 cannot load it; v1.0.0
   (2026-11-13) can**
   ([card](https://huggingface.co/IFM/Jais-3-7B-GGUF/raw/main/README.md)).
4. **llama-swap v277 is not urgent here.** The earlier report called the
   v277 security fix "urgent". It rejects cross-site browser requests that
   carry **Basic auth**
   ([b6204f4](https://github.com/mostlygeek/llama-swap/commit/b6204f496b811342835303489cf7f690d5fc1ee9)).
   It changes nothing for a deployment with no `apiKeys`, like peacelily's
   tailnet-only one. Any page open in a tailnet browser could reach
   llama-swap before v277 and still can after it.
5. **#20837 has a fix.**
   [llama.cpp #20837](https://github.com/ggml-org/llama.cpp/issues/20837)
   (Qwen3.5 tool calls dropped when made inside the thinking block) was
   **fixed on 2026-11-14 by #32271**. The fix is in v1.1.0 (2026-11-26).
   It is not in b9190 or v1.0.0
   ([compare](https://github.com/ggml-org/llama.cpp/compare/3c311796f2743669e8a0a41a37751654cda627ed...v1.1.0)).
   It was a parser fix, not a template re-upload.
6. **The "re-pull GGUFs older than 2026-03-05" advice doesn't match the
   9B repo.** `unsloth/Qwen3.5-9B-GGUF` was last uploaded on 2026-03-02,
   *before* the 2026-03-05 template fix. So either the re-upload skipped
   that repo or the fix date is off. Either way, a fresh pull of the 9B
   gets nothing newer
   ([commits](https://huggingface.co/api/models/unsloth/Qwen3.5-9B-GGUF/commits/main)).

Two smaller points:
- The MTP limits conflict between sources. PR #22673 says parallel
  decoding and vision "work, but not fully optimised". Unsloth's card
  (2026-05-20) says "`-np > 1` and `--mmproj` are not yet supported with
  MTP"
  ([PR](https://github.com/ggml-org/llama.cpp/pull/22673),
  [card](https://huggingface.co/unsloth/Qwen3.6-35B-A3B-MTP-GGUF/raw/main/README.md)).
  The applied config follows the stricter one.
- The landscape report's "Recommended model set" sketch is superseded by
  what was applied (below).

## nixos-26.05 lags on the AI stack; unstable and 26.11 match

The 26.05 branch stopped taking AI package bumps months ago. Unstable and
the brand-new `nixos-26.11` (branched 2026-11-28; backport PRs such as
[#594612](https://github.com/NixOS/nixpkgs/pull/594612) already open) are
nearly identical. Master is a few days ahead on llama.cpp. Versions below
come from local `nix eval` at each rev; master is read from
`package.nix`:

| Package | 26.05 (lock) | unstable (lock) | 26.11 (2026-11-28) | master (2026-11-29) |
|---|---|---|---|---|
| llama-cpp | **9190** | 1.0.0 | 1.0.0 | **1.1.0** |
| llama-swap | 224 | **268** | 268 | 268 (276 PR open) |
| librechat | 0.8.6 | 0.8.8 | 0.8.8 | 0.8.8 |
| wyoming-faster-whisper / ctranslate2 | 3.1.0 / 4.7.2 | 3.9.1 / 4.8.5 | same | – |
| wyoming-piper | 2.2.2 | 2.5.4 | 2.5.4 | – |
| torch | 2.11.0 | 2.15.0 | 2.15.0 | – |
| vllm | 0.16.0 | 0.34.0 | 0.34.0, **broken with CUDA** | – |
| ollama | 0.40.3 | 0.40.16 | 0.40.17 | 0.40.18 |
| qdrant | 1.17.1 | 1.18.2 | 1.18.2 | 1.18.2 |
| default CUDA | 12.9 | 13.5 | 13.5 | – |
| NVIDIA driver (production) | 595.71.05 in the lock (local) | 595.112.07, latest 615.78.08 | **620.73.04** | – |

**Release history.** llama.cpp moved to semver in nixpkgs during the
autumn: 0.7.0 on 2026-10-23, then 1.0.0
([#587662](https://github.com/NixOS/nixpkgs/pull/587662), 2026-11-13),
then 1.1.0
([#593663](https://github.com/NixOS/nixpkgs/pull/593663), 2026-11-27,
master only). llama-swap's last merged bump was 262→268
([#575798](https://github.com/NixOS/nixpkgs/pull/575798), 2026-11-02). The
open [#584989](https://github.com/NixOS/nixpkgs/pull/584989) targets 276
(opened 2026-11-08, no review). No PR carries 277.

**Packages that don't exist.** These are not packaged at all: sglang,
speaches, text-embeddings-inference (init PR
[#545378](https://github.com/NixOS/nixpkgs/pull/545378) open since
2026-07-24), gpustack, llamactl, ik_llama.cpp and top-level kokoro.
`local-ai` is stuck at 2.28.0 while upstream is at v5.1.0
([nixpkgs](https://github.com/NixOS/nixpkgs/blob/master/pkgs/by-name/lo/local-ai/package.nix)).

### NixOS modules

**`services.llama-swap`** is the one peacelily uses. On 26.05 it has only
these options: `enable, package, listenAddress, port, openFirewall,
tls.*, settings`. `settings` is freeform YAML, so newer upstream keys
(`groups`, `hooks`, `macros`, `peers`) pass through untouched. The
module's ExecStart passes only `--listen` and `--config`
([26.05 module](https://github.com/NixOS/nixpkgs/blob/nixos-26.05/nixos/modules/services/networking/llama-swap.nix)).

Unstable and master added two things
([master module](https://github.com/NixOS/nixpkgs/blob/master/nixos/modules/services/networking/llama-swap.nix)):
- `validateConfigFile` (default on since 2026-10-07), which runs
  `llama-swap -validate` at build time.
- `XDG_CACHE_HOME=/var/cache/llama-swap`, plus
  `LLAMA_CACHE=…/huggingface/hub` and `CacheDirectory`.

Two module PRs are open: `loadModels`
([#541069](https://github.com/NixOS/nixpkgs/pull/541069), 2026-07-12; a
reviewer objected to llama.cpp-specific code in a generic proxy module)
and declarative `backends.llama-cpp`
([#549947](https://github.com/NixOS/nixpkgs/pull/549947), 2026-08-06).

**`services.llama-cpp`** moved to RFC42 `settings` on 2026-06-09
([#528626](https://github.com/NixOS/nixpkgs/pull/528626)). The 26.11
release notes replace `modelsPreset` with `settings.models-preset`.
Multi-instance support is still an open PR
([#488117](https://github.com/NixOS/nixpkgs/pull/488117)). peacelily
doesn't use this module.

**`services.librechat`** exists on 26.05. With `enableLocalDB` it sets
`MONGO_URI = "mongodb://localhost:27017"` with no database name, so data
lands in Mongo's `test` db (local: line 289 of the 26.05 module). The
issue, [#563577](https://github.com/NixOS/nixpkgs/issues/563577)
(2026-09-15), is open. The fix PR
[#563584](https://github.com/NixOS/nixpkgs/pull/563584) closed unmerged.
An alternative, `localDB.name`
([#564312](https://github.com/NixOS/nixpkgs/pull/564312)), is open.
peacelily already overlays `mongodb = mongodb-ce`, so the Discourse
warning that SSPL MongoDB builds from source does not apply here.

## Blackwell needs no special settings, as long as `cudaCapabilities` stays default

On every channel, the default `cudaCapabilities` **include 12.0 (sm_120)**
(local). On 26.05 the list is `7.5 … 10.3, 12.0, 12.1`; unstable and
26.11 add 10.7. So the cached "fat" builds already contain RTX 5060 Ti
kernels.

**Where the cache comes from.** The NixOS-CUDA team's Hydra runs enabled
jobsets for 26.05, 26.11 and unstable. Each jobset builds from the
`-small` channel of the same name and publishes `nixos-<ver>-cuda`
channels. It populates **cache.nixos-cuda.org**: "~2k cudaSupport-sensitive
packages", "intended to be used for internal development purposes only"
([hydra-jobsets](https://github.com/nixos-cuda/hydra-jobsets)).

**Which builds were found there** (local narinfo probes, HTTP 200 on
cache.nixos-cuda.org, 404 on cache.nixos.org and nix-community):
- The 26.05 lock: llama-cpp, torch, ctranslate2, faster-whisper,
  wyoming-faster-whisper, kokoro, onnxruntime and whisper-cpp.
- The unstable lock: the same set.

**Narrowing the capabilities costs the cache.** A maintainer stated on
2026-10-06: "We only cache the default set of `cudaCapabilities`." The
issue reporter's `cudaCapabilities = [ "12.0" ]` meant torch "takes
several hours" to build locally
([#555389](https://github.com/NixOS/nixpkgs/issues/555389)).
`ai-server.nix`'s "default config on purpose" comment is exactly right.
The only config seen trading the cache away on purpose did it for
roughly 10× faster local builds on a fixed 3090
([basnijholt](https://github.com/basnijholt/dotfiles/blob/main/configs/nixos/hosts/pc/package-overrides.nix))
[single].

**Other caches.**
- The Flox cache (`cache.flox.dev`) builds against Flox's own nixpkgs
  fork and "does not currently build against Nixpkgs release channels",
  so channel pins rarely hit it ([wiki](https://wiki.nixos.org/wiki/CUDA)).
- `cuda-maintainers.cachix.org` is gone (HTTP 401). A stale `nix.conf`
  entry for it causes confusing errors
  ([Discourse 80243](https://discourse.nixos.org/t/why-does-my-flake-keep-trying-to-access-cuda-maintainers-cachix/80243),
  2026-09-23).
- The repo already has cache.nixos-cuda.org with key
  `cache.nixos-cuda.org:74DUi4Ye579gUqzH4ziL9IyiJBlDpMRn9MBN8oNan9M=`
  (`modules/nixos/features/nix.nix`).

### The driver is the real constraint

The Discourse thread on NVIDIA driver updates (2026-11-13) found that
stable's production driver "is just never updated" and was exposed to
several high-profile CVEs. The maintainer said they don't backport
"due to stability concerns". After that thread, release-26.05 production
went 595.71.05 → 595.112.07 for the September 2026 security bulletin, on
2026-11-22
([Discourse 81178](https://discourse.nixos.org/t/nvidia-whats-the-current-status-sha256-keys-update/81178)).

**This flake's 26.05 lock predates that backport.** peacelily evaluates to
`nvidia-x11-595.71.05`. Every newer-sounding attribute (`latest`,
`bleeding_edge`) is also 595.71.05, and `new_feature` is 590.48.01
(local). **There is no ≥615 driver anywhere in the 26.05 lock.** The only
ways past 595 are `nvidiaPackages.mkDriver` with hand-copied hashes (the
wiki gained a hash-fetching script on 2026-11-14) or 26.11's 620.73.04
([unstable PR #583684](https://github.com/NixOS/nixpkgs/pull/583684)).

**Why that matters: newer CUDA toolchains on R595.** A vLLM build-fix PR
reports "vLLM crashes on start if using driver R595 (but works on R615)
with `cudaErrorUnsupportedPtxVersion`". It was tested on Blackwell
([#572573](https://github.com/NixOS/nixpkgs/pull/572573), 2026-10-10)
[single]. Unstable's CUDA packages use CUDA 13.5. Whether
llama.cpp 1.0.0 built with 13.5 runs on 595.71.05 was not verified. The
risk is the same PTX-version class of failure, and that is why the
branch did not take unstable's llama.cpp.

The rest of the driver setup is already right in `nvidia.nix`:
- `hardware.nvidia.open = true`, which Blackwell GeForce requires
  ([NVIDIA forum](https://forums.developer.nvidia.com/t/rtx-50-series-blackwell-gpu-drivers-on-linux/335669);
  not a NixOS primary source).
- The LTS kernel (6.18.63, local), which matches the Discourse advice not
  to use `linuxPackages_latest` with NVIDIA.

### CUDA team governance

The nixpkgs CUDA team split at NixCon Kraków on 2026-09-25 ("CUDA is Dead:
Long Live CUDA",
[Discourse 80942](https://discourse.nixos.org/t/cuda-is-dead-long-live-cuda/80942)).
A Steering Committee super-majority acknowledged the removal of one
maintainer
([#583373](https://github.com/NixOS/nixpkgs/pull/583373), 2026-11-04).
Day-to-day packaging continues: flashinfer and vLLM work, standalone
cuBLAS. For a downstream user it is governance noise. The one thing to
watch is who funds and runs cache.nixos-cuda.org, which nobody has
documented.

## Community: overrides and model registries, not flakes

The surviving community flakes have narrowed:
- **nixified-ai/flake** (846★, pushed 2026-11-28) is now essentially a
  ComfyUI flake. Its LLM UIs are "deprecated due to lack of funding"
  ([README](https://github.com/nixified-ai/flake)).
- **numtide/llm-agents.nix** (2.3k★) packages agent CLIs, not inference
  servers.
- **llama.cpp's own flake** is maintained (Nix commits on 2026-11-17 and
  2026-11-26) but ships **no flake.lock and no binary cache**
  ([flake.nix](https://github.com/ggml-org/llama.cpp/blob/master/flake.nix)).
  Consuming it means building CUDA yourself on a floating nixpkgs.

**The dominant pattern** in active 2026 configs is
`pkgs.llama-cpp.override { cudaSupport = true; }` plus `overrideAttrs`
with a newer `src`. One current example pins a master commit, writes
`COMMIT` via `leaveDotGit`, and adds `cudaPackages.cuda_nvml_dev` because
"ggml-cuda includes nvml.h … which nixpkgs' llama-cpp does not provide
yet". It also sets `npmRoot = "ui/apps/chat"` for the web UI that moved
on 2026-11-16
([basnijholt](https://github.com/basnijholt/dotfiles/blob/main/configs/nixos/hosts/pc/package-overrides.nix))
[single]. These are the two traps to expect when overriding 26.05's
expression to a 2026-11 source.

**Model registries.** The better llama-swap configs share a shape:
- A typed model registry in Nix, rendered into
  `services.llama-swap.settings.models`.
  [khanelinix](https://github.com/khaneliman/khanelinix/blob/main/modules/nixos/services/llm/llama-swap.nix)
  (345★) has per-model `contextSize`, `cpuMoeLayers`, `ttl` and
  assertions.
  [wimpysworld](https://github.com/wimpysworld/nix-config/tree/main/nixos/_mixins/server/llama-server)
  (734★) selects models by host VRAM and pins HF revisions.
- `--fit` instead of hand-tuned `-ngl`/`--n-cpu-moe`. One config states
  it plainly: "setting n-cpu-moe turns it off"
  ([rfaulhaber](https://github.com/rfaulhaber/dotfiles/blob/main/nix/hosts/hyperion/models.nix)).
- A persistent group for small always-on models
  ([basnijholt ai.nix](https://github.com/basnijholt/dotfiles/blob/main/configs/nixos/hosts/pc/ai.nix)).

**Hardening overrides.** khanelinix forces `DynamicUser`, `PrivateUsers`
and `MemoryDenyWriteExecute` off for ROCm's JIT. No CUDA config was found
that needed the same.

**Project status.**
- **ik_llama.cpp** is not in nixpkgs. Its own flake was last synced on
  2026-03-24. The usable package is xddxdd's NUR `ik-llama-cpp`
  (`0-unstable-2026-11-23`, `cudaSupport`, auto-updated)
  ([NUR](https://github.com/xddxdd/nur-packages/blob/master/pkgs/uncategorized/ik-llama-cpp/default.nix))
  [single maintainer].
- **vLLM** has no dominant flake, and native nixpkgs vLLM with CUDA
  remains broken.
- **Speaches and kokoro-fastapi** exist only as personal derivations or
  containers.

**New 2026 tooling.**
- **`fetchFromHuggingFace`** (nixpkgs, 2026-07-18; git/xet based;
  unstable and master only, absent from 26.05)
  ([source](https://github.com/NixOS/nixpkgs/blob/master/pkgs/build-support/fetchhuggingface/default.nix)).
- **eordano/nix-hug**, which builds offline HF caches pinned to revisions
  ([README](https://github.com/eordano/nix-hug)) [single maintainer, 7★].
- Two routers with NixOS modules, announced on Discourse on 2026-06-04:
  **LLMhop** and **infernix**
  ([Discourse 78057](https://discourse.nixos.org/t/nixos-module-that-runs-your-llm-inference-servers-and-routes-between-them/78057)).

**What Discourse itself discusses.** Apart from the driver and CUDA team
threads, it says little that is specific: one complaint that llama-cpp
configuration has no tutorials
([80487](https://discourse.nixos.org/t/llama-cpp-lack-of-configuration-tutorial-videos/80487)),
and one "ML on Nix is an unbearable mess" thread
([75847](https://discourse.nixos.org/t/properly-dealing-with-ml-cuda-python/75847)).
No 2026 thread covers an RTX 50-series card, LibreChat, Qdrant or
Wyoming on NixOS. Reddit and Matrix were not reachable.

## llama.cpp b9190 and llama-swap 268: the settings that matter

Every flag the config needs exists in b9190 with master's spelling (code
read at the tag; `--help` checked locally). The ones with traps:

| Setting | b9190 behaviour | Consequence |
|---|---|---|
| `--fit [on\|off]` | Default **on**. Keeps a user-set `-c`. **Aborts placement if `-ngl` or any tensor override (`--n-cpu-moe`) is set**, logging "failed to fit params" ([fit.cpp](https://github.com/ggml-org/llama.cpp/blob/b9190/common/fit.cpp#L340)) | Chat models drop `--gpu-layers 99`; no `--n-cpu-moe` on the 35B |
| `--spec-type` | Comma list; repeated flags **append** ([arg.cpp](https://github.com/ggml-org/llama.cpp/blob/b9190/common/arg.cpp#L3628)) | `ngram-simple` must be removed, not overridden, on the MTP entry |
| `--spec-draft-n-max` | Default **16** in b9190 (3 on master) | Set 2–3 for one MTP head |
| `-hf repo[:quant]` | Default Q4_K_M, else the first file; **auto-downloads mmproj** unless `--no-mmproj`; with `draft-mtp` it auto-fetches an `mtp-*` sibling as the draft ([arg.cpp](https://github.com/ggml-org/llama.cpp/blob/b9190/common/arg.cpp#L452)) | `--no-mmproj` on MTP and resident entries; Qwen3.8's sidecar would be found (subdirectory not tested) |
| `--chat-template-kwargs '{"enable_thinking":…}'` | **Deprecated**: "Use --reasoning on / --reasoning off" | Replaced by `--reasoning` |
| `--reranking` | Sets `embedding = true` **and** `pooling = rank` | One flag is enough |
| reranker ubatch | Query + document must fit **one ubatch**; larger ubatches grow memory ~O(n²) (open [#27715](https://github.com/ggml-org/llama.cpp/pull/27715)) | `-ub 8192` with `-c 16384`; watch VRAM |

**MTP regressions to know about.**
- **MTP + `--fit` crash.** [#24117](https://github.com/ggml-org/llama.cpp/issues/24117)
  was reported on b9503 ("after recent changes"; workaround `--fit off`)
  and closed on 2026-06-09 by its reporter: "fixed at least as of version
  9554". The fix PR it names (#24321) was closed unmerged. b9190 predates
  the reported range. The crash came back in another form:
  [#28172](https://github.com/ggml-org/llama.cpp/issues/28172) (build
  10741, 2026-09-01, CUDA, Qwen3.6-35B-A3B-MTP among others) says fit
  leaves no VRAM for the MTP context once the model is offloaded to the
  CPU, so loading crashes. That build already fits the MTP context as an
  extra model (#27496), and the issue was closed as stale with no fix.
  The fit commits between it and v1.1.0 (#31569, #31185, #21231) don't
  touch that path. So for an offloaded MTP model, 1.1.0 is **not known to
  be fixed**; the `llama-cpp-1.1` branch places the 35B by hand.
- **Qwen3.8-27B OOM.** Native MTP reserving a separate CUDA compute arena
  OOMs on Qwen3.8-27B with b10194
  ([#27282](https://github.com/ggml-org/llama.cpp/issues/27282)), closed
  not_planned on 2026-10-09.
- **Crash on the same cards.** A Qwen3.6-27B-MTP CUDA crash after 3–4
  agentic prompts on 2× 5060 Ti with b9186
  ([#23210](https://github.com/ggml-org/llama.cpp/issues/23210)), closed
  not_planned [single].

**llama-swap keys.** The facts to keep in mind:
- **`globalTTL`, not `ttl`.** The only TTL keys are top-level `globalTTL`
  and per-model `ttl`. YAML decoding is **not strict** in v224 or v277
  ([config.go v277](https://github.com/mostlygeek/llama-swap/blob/v277/internal/config/config.go#L224)),
  so the old top-level `ttl = 3600` was silently ignored.
- **Validation is loose for the same reason.** `-validate` only proves
  the config loads ([llama-swap.go](https://github.com/mostlygeek/llama-swap/blob/v277/llama-swap.go#L111)).
  A misspelled key still passes.
- **Legacy `groups` still works.** Top-level `groups` is a "permanent
  backwards-compat" form of `routing.router.settings.groups`. It is
  incompatible only with the capacity router
  ([groups-and-matrix.md](https://github.com/mostlygeek/llama-swap/blob/v277/docs/kb/guides/routing/groups-and-matrix.md)).
- **Changes from v224 to v277:**
  - v225: `/metrics` needs an API key once keys are configured.
  - v252: `-validate`.
  - v256: TTL counts from "model ready".
  - v274: aliases equal to their own model ID are rejected.
  - Profiles' legacy list syntax was dropped (unused here).

  ([releases](https://github.com/mostlygeek/llama-swap/releases))

## Applied in this branch (commit `6aea625`)

The commit touches `modules/nixos/features/ai-server.nix` and one line of
`agent-opencode.nix`.

**Local verification (2026-11-29):**
- The generated config passes `llama-swap -validate` with 268: "config is
  valid: 7 model(s), 0 peer(s)".
- llama-swap 268 is a cache.nixos.org hit.
- b9190's `llama-server --help` lists `--reasoning [on|off|auto]`,
  `--spec-type` with `draft-mtp`, `--spec-draft-n-max`, `--pooling`,
  `--reranking`, `--fit` and `--no-mmproj`.
- `just check` passes on all hosts.

**1. llama-swap 224 → 268 from nixos-unstable.** The change is
`services.llama-swap.package = unstable.llama-swap`. llama-swap is pure Go
with no CUDA, so it pulls nothing else from unstable. Three facts make
the 26.05 module safe with the newer binary:
- The module's CLI contract (`--listen`, `--config`) is unchanged.
- `settings` is freeform.
- `validateConfigFile` doesn't exist on 26.05, so nothing runs `-validate`
  at build time.

It brings 44 releases of fixes, including the v256 TTL fix and the
Prometheus endpoint
([releases](https://github.com/mostlygeek/llama-swap/releases),
[#575798](https://github.com/NixOS/nixpkgs/pull/575798)).

**2. `ttl` → `globalTTL = 3600`.** The old key was ignored (see above), so
chat models never unloaded.

**3. A resident group, preloaded.** The group is `groups.resident`
(`persistent`, `swap = false`, `exclusive = false`) with
`qwen3-embedding:0.6b`, `qwen3-reranker:0.6b` and `qwen3.5:4b`. Each
member has `ttl = 0`, and `hooks.on_startup.preload` loads them at
startup.

Why it matters:
- LibreChat's `titleModel` and OpenCode's `qwen-small` no longer evict
  the 35B on every new conversation.
- Loading the small models first lets `--fit` size each chat model
  around them, instead of a small model failing to fit later.
- The cost is about 5 GB of VRAM held permanently [est, from file sizes
  plus KV].

Because of the non-strict decoding, `-validate` cannot prove that
`hooks.on_startup.preload` was recognised. Bring-up check 2 confirms it.

**4. `qwen3.5:35b-a3b` → `qwen3.6:35b-a3b` with MTP.** This replaces the
OpenCode `qwen-moe` model and LibreChat's large model. The card gives
SWE-bench Verified 73.4 vs 70.0 and Terminal-Bench 2.0 51.5 vs 40.5
([card](https://huggingface.co/Qwen/Qwen3.6-35B-A3B)) [vendor].

The entry:
- `-hf unsloth/Qwen3.6-35B-A3B-MTP-GGUF:UD-Q4_K_XL` (the repo with the
  head) and `--no-mmproj` (Unsloth: mmproj is unsupported with MTP, and it
  costs 0.9 GB).
- `--parallel 1`.
- `--spec-type draft-mtp --spec-draft-n-max 2`, with `ngram-simple`
  removed from `chatFlags` for this entry. The value 2 is Unsloth's README
  command; PR #22673 measured about 72% acceptance at 3.
- The card's precise-coding preset: `--temp 0.6 --top-p 0.95 --top-k 20
  --min-p 0`. Presence penalty stays at its default of 0, as the card
  asks.
- No `-ngl` and no `--n-cpu-moe`, so `--fit` keeps MoE experts on the
  CPU around the fixed 64K context.

Two related changes:
- The OpenCode model id in `agent-opencode.nix` was renamed to match.
- The LibreChat model list was updated.

Whether MTP still pays off with CPU-resident experts is unknown. If it
doesn't, the comment says to drop the two `--spec` flags.

**5. embeddinggemma-300M → Qwen3-Embedding-0.6B.** The entry is
`-hf Qwen/Qwen3-Embedding-0.6B-GGUF:Q8_0`, 0.64 GB. That is the official
repo, which has only Q8_0 and f16
([tree](https://huggingface.co/api/models/Qwen/Qwen3-Embedding-0.6B-GGUF/tree/main)).
- Flags: `--embeddings --pooling last`. The GGUF's own default is
  `pooling_type = 3` (last).
- Context is 16K, with an 8192 ubatch so long inputs fit one batch.
- It replaces a 2K-context embedder with a 32K one that covers Egyptian
  Arabic. Qdrant has no collections yet, so no re-embed is needed.

**6. New: Qwen3-Reranker-0.6B.** The entry is
`-hf ggml-org/Qwen3-Reranker-0.6B-Q8_0-GGUF` with `--reranking`. That
conversion carries `pooling_type = 4` (rank), the classifier labels and a
`chat_template.rerank`. This is the llama.cpp-native kind that works with
`/v1/rerank`
([tree](https://huggingface.co/api/models/ggml-org/Qwen3-Reranker-0.6B-Q8_0-GGUF/tree/main)).
The official `Qwen/Qwen3-Reranker-0.6B-GGUF` does not exist.

**7. `qwen3.5:4b`: Q8_0 → Q4_K_M (2.74 GB).** It is now resident, with
`--reasoning off` and `--no-mmproj`, and keeps `--gpu-layers 99`. Titles
need no thinking or vision, and the smaller quant keeps the resident set
small.

**8. `--reasoning on|off` replaces the deprecated `enable_thinking`
kwargs.** `qwen3.5:9b-coding` now runs **thinking off**: on b9190,
Qwen3.5 tool calls made inside the thinking block are dropped (#20837,
fixed only in 1.1.0). The two 9B chat entries keep their mmproj for photo
captions and Arabic OCR.

**9. Chat models drop `--gpu-layers 99`.** With the resident group
holding VRAM, an explicit `-ngl` would disable `--fit`, and a 9B with a
64K KV cache could fail to load. With the flag gone, `--fit` offloads a
few layers instead. Embedding, reranker and 4B entries keep `-ngl 99`,
because they load first into an empty card.

**10. LibreChat `MONGO_URI = lib.mkForce
"mongodb://localhost:27017/LibreChat"`.** This works around
[#563577](https://github.com/NixOS/nixpkgs/issues/563577) (the 26.05
module, line 289, names no database). peacelily hasn't been redeployed
since LibreChat was added, so the `test` db should be empty. If an older
deploy did write there, that data stays in `test`.

One stale comment remains: the VRAM-budget comment above
`services.llama-swap` in `ai-server.nix` still says "the embedding model
stays resident (~0.5 GB)". It is harmless and can be fixed with the next
edit.

## Applied in the `llama-cpp-1.1` branch (stacked on this one)

**llama.cpp b9190 → 1.1.0, on 26.05's CUDA 12.9.**
- *Packaging:* nixpkgs master's expression (`e67be87`, #593663) is vendored
  as `modules/packages/_llama-cpp/package.nix` (the `_` keeps import-tree
  off it) and called with `pkgsCuda.callPackage`. That brings master's
  src and npm hashes, the `cuda_nvml_dev` input and the current web-UI
  `npmRoot` (`ui/lib/ui` at 1.1.0) with it, instead of re-deriving them
  in an `overrideAttrs` of 26.05's b9190 expression. Two changes: 26.05
  names `cudaPackages.cccl` `cuda_cccl`, and the nixpkgs `updateScript` is
  dropped. Both fetches (src, npm deps) were prefetched locally.
- *sm_120 only:* an `overrideAttrs` on this one derivation swaps
  `-DCMAKE_CUDA_ARCHITECTURES` from the nine default capabilities to
  `120a-real` (RTX 5060 Ti; upstream's own Blackwell default, and what a
  plain `120` becomes in ggml's CMake). `pkgsCuda`'s capabilities stay
  default, so torch, CTranslate2 and onnxruntime still substitute from
  cache.nixos-cuda.org. Checked with `nix derivation show`.
- *Where it builds:* `buildOnTarget = true` for peacelily in
  `hosts-registry.nix`, so `deploy` builds its closure there. This is
  only safe after the first bring-up deploy of `local-ai-research` (#27), which gives
  peacelily the cache.nixos-cuda.org substituter (`features/nix.nix`):
  before that, a target build compiles torch etc. from source.
- *Flags:* every llama-server flag `ai-server.nix` uses exists at v1.1.0
  with the same meaning (`common/arg.cpp`). `--no-webui` is now an alias
  of `--no-ui`, and `--reasoning off` still sets `enable_thinking=false`.
- *MTP + `--fit` (see "MTP regressions"):* `qwen3.6:35b-a3b` now sets
  `--gpu-layers 99 --n-cpu-moe 36`. An explicit `--n-cpu-moe` makes fit
  abort ("tensor_buft_overrides already set by user") and keeps MTP on.
  36 of 40 layers' experts on the CPU is an estimate, about 7 GB on the
  GPU beside the residents, Whisper and Kokoro. Tune it on peacelily.
  Bring-up check 8 uses the same placement.
- *Gains taken:* `jais3:7b` (port 8017, `IFM/Jais-3-7B-GGUF:Q4_K_M`,
  5.59 GB, 32K, `--fit` places it; also in LibreChat's list).
  `qwen3.5:9b-coding` keeps `--reasoning off`, with a comment that #20837
  is fixed (#32271) so thinking can be retried there.

## Deliberately not applied (yet)

**llama-swap v277 overlay.**
- *Why not:* the fix only matters for Basic-auth `apiKeys` in a browser.
  No keys are set, and the port is admitted on tailscale0 only. Its other
  fix parses fractional `nvidia-smi` temperatures on 620.x drivers. That
  becomes relevant on 26.11
  ([v277](https://github.com/mostlygeek/llama-swap/releases/tag/v277)).
- *Next step:* when moving to 26.11, or when adding `apiKeys`, first look
  for a ≥277 bump in nixpkgs (#584989 is at 276). Otherwise use the
  overlay below on butternut. The hashes come from `lib.fakeHash` builds.
  Base it on unstable's expression, not 26.05's: the 26.05 one is
  structurally older (Go 1.26, no `embed_ui`, two outputs).

  ```nix
  # PROPOSAL: not applied. Untested; hashes from fakeHash builds on butternut.
  llama-swap-277 = unstable.llama-swap.overrideAttrs (old: {
    version = "277";
    src = old.src.override { tag = "v277"; hash = lib.fakeHash; };
    vendorHash = lib.fakeHash;
    excludedPackages = old.excludedPackages ++ ["docbot/gensource" "docs/gen"];
    # preBuild copies passthru.ui, so the UI override must land in passthru.
    # If npmDeps isn't re-derived, set npmDeps = fetchNpmDeps { ... } instead.
    passthru = old.passthru // {
      ui = old.passthru.ui.overrideAttrs { npmDepsHash = lib.fakeHash; };
    };
  });
  ```

  The `excludedPackages` addition and the 276 hashes come from
  [#584989's diff](https://github.com/NixOS/nixpkgs/pull/584989/files).

**wyoming-faster-whisper 3.9.1, ctranslate2 4.8.5, wyoming-piper 2.5.4,
torch 2.15 from unstable.**
- *Why not:* they come from `pkgsCuda`. Switching them to unstable means
  CUDA 13.5 on the R595 driver, which is the same blocker as llama.cpp.
  Unstable's CUDA builds are cached (local), so the cost is risk, not
  build time.
- *Hazard:* in July 2026, a ctranslate2 change made nvcc fall back to
  sm_52 and broke every CUDA dependent. "Hydra stays green because the
  default build is CPU-only"
  ([#537495](https://github.com/NixOS/nixpkgs/pull/537495)).
- *Next step:* with 26.11, all of these move together. Check GPU use with
  `nvidia-smi` while a Wyoming transcription runs.

**LibreChat ≥ 0.8.9.**
- *Why:* the 26.05 lock has 0.8.6 (local), and every nixpkgs branch has
  0.8.8. Two security issues are open:
  - "security issues < 0.8.9", including CVE-2026-137586 (CVSS 8.7,
    network, no-auth DoS)
    ([#594106](https://github.com/NixOS/nixpkgs/issues/594106),
    2026-11-27).
  - Unauthorised file access via chat-attachment `file_id`
    ([#591303](https://github.com/NixOS/nixpkgs/issues/591303)).
- *Mitigation:* 3080 is tailnet-only and registration is closed.
- *Next step:* watch #594106 for a bump PR. Once 0.8.9 is in
  nixos-unstable, set
  `services.librechat.package = unstable.librechat`. LibreChat is Node,
  with no CUDA. Check that the 26.05 module's env and config layout still
  matches, because the module was not diffed across branches. Taking
  0.8.8 now would not close the CVEs.

**NVIDIA driver CVE fix (595.71.05 → 595.112.07).**
- *Why not:* release-26.05 has it since 2026-11-22 (Discourse 81178), but
  it arrives only with a `nixpkgs` lock update. That is the user's call,
  and it also moves every CUDA store path.
- *Next step:* before `nix flake update nixpkgs`, confirm the CUDA cache
  has the new rev's llama-cpp. The probe runs read-only from butternut:

  ```bash
  #!/usr/bin/env bash
  # Probe cache.nixos-cuda.org for the CUDA llama-cpp of the current nixos-26.05 head.
  set -euo pipefail
  rev=$(git ls-remote https://github.com/NixOS/nixpkgs refs/heads/nixos-26.05 | cut -f1)
  out=$(nix eval --raw --impure --expr "
    (import (builtins.fetchTarball \"https://github.com/NixOS/nixpkgs/archive/$rev.tar.gz\") {
      config = { allowUnfree = true; cudaSupport = true; };
    }).llama-cpp.outPath")
  hash=$(basename "$out" | cut -d- -f1)
  echo "$rev $out"
  curl -s -o /dev/null -w '%{http_code}\n' "https://cache.nixos-cuda.org/$hash.narinfo"   # want 200
  ```

  Repeat the probe for `python313Packages.torch` and `ctranslate2`.

**Moving the fleet to NixOS 26.11.** This is the step that unblocks the
three items above. It brings driver 620.73.04, llama-cpp 1.0.0, llama-swap
268 with `validateConfigFile`, CUDA 13.5 and a cached `channel-26.11`
jobset. It is a whole-fleet decision, not a peacelily tweak. Things to
fix during the move:
- The 26.11 llama-swap module sets `environment.XDG_CACHE_HOME`, which
  conflicts with `ai-server.nix`'s definition. Either drop ours and accept
  the module's `/var/cache/llama-swap` (re-downloading about 30 GB of
  models, or moving the cache directory by hand), or `mkForce` ours.
- `validateConfigFile` will then run at build time, which is free with
  268.
- `services.ollama.models` was renamed to `modelsDir`, and
  `services.llama-cpp` moved to `settings`. Neither is used here.
- *Next step:* wait for the release announcement and for hydra's
  `channel-26.11` to settle. Then bump `nixpkgs` to `nixos-26.11` on a
  thread branch and run `just eval-all`.

**Qwen3.8-27B and Jais-3-7B entries.**
- **Qwen3.8-27B:** the resident group changes the arithmetic [est].
  - UD-IQ3_S (12.04 GB) + the 1.37 GB MTP sidecar + a 32K KV cache, plus
    about 5 GB of residents and about 1.5 GB of Whisper, overshoots 16 GB.
    So `--fit` would push dense layers to the CPU, which defeats a dense
    model.
  - #27282 (MTP arena OOM on this exact model) adds risk.
  - An A/B is still worth running, with UD-IQ3_XXS and the residents
    stopped, by hand like bring-up check 8, before adding an entry. The
    card's thinking preset is `temp 1.0, top_p 0.95, top_k 20,
    presence 0`
    ([card](https://huggingface.co/unsloth/Qwen3.8-27B-GGUF/raw/main/README.md)).
- **Jais-3-7B:** added in the `llama-cpp-1.1` branch as `jais3:7b`
  (Q4_K_M, 5.59 GB; the card suggests Q8_0, 9.57 GB). The entry takes no
  `--temp`: the card suggests 0.7 and `reasoning_effort "high"` for
  Arabic, which clients can send per request. Per the
  [card](https://huggingface.co/IFM/Jais-3-7B-GGUF/raw/main/README.md),
  "with `--jinja`, llama.cpp detects the K2 Horizon template".

**ik_llama.cpp via NUR.** Its edge is MoE offload speed, which is the
35B's exact situation. It is only worth it if the bring-up numbers
disappoint.
- *Next step:* import xddxdd's `ik-llama-cpp` derivation with
  `cudaSupport`, build it on butternut (no cache exists), and point a
  second entry's `cmd` at its `llama-server`.
- *Trap:* skip `GGML_NATIVE` unless it is built on peacelily. The
  cc-wrapper strips `-march=native`, which "lands in an iqk stub path"
  ([DavHau](https://github.com/DavHau/hyperconfig/blob/main/guests/bam-inference/ik-llama-cpp.nix))
  [single].

**Pinned model revisions.**
- *Problem:* `-hf` follows `main`, and these repos move. Unsloth
  re-uploaded Qwen3.8 quants on 2026-11-10/12, and the official Qwen3.6
  template changed on 2026-11-07
  ([commits](https://huggingface.co/api/models/Qwen/Qwen3.6-35B-A3B/commits/main)).
- *Why FODs don't fit peacelily:* `fetchFromHuggingFace` is unstable-only,
  and multi-GB GGUFs as fixed-output derivations would be built on
  butternut and copied through the deploy closure.
- *Next step:* for the 0.6B models, a `fetchurl` on
  `https://huggingface.co/<repo>/resolve/<rev>/<file>` with `-m` is cheap
  ([Nemo157's fetchHF](https://github.com/Nemo157/dotfiles/blob/main/nixos/mithril/services/llama/models/default.nix)).
  For the 35B, a preseed oneshot that downloads a pinned revision into the
  cache directory is the better fit
  ([wimpysworld preseed](https://github.com/wimpysworld/nix-config/tree/main/nixos/_mixins/server/llama-server)).

**systemd sandbox notes.** The 26.05 llama-swap unit runs llama-server
children under `DynamicUser`, `ProtectSystem=strict`, `PrivateUsers`,
`MemoryDenyWriteExecute`, an empty `CapabilityBoundingSet` and
`WorkingDirectory=/tmp`, with `PrivateDevices=false`. Four consequences:
- The existing `CacheDirectory = "llama.cpp"` + `XDG_CACHE_HOME` override
  is what makes `-hf` work. Files land under
  `/var/cache/private/llama.cpp`.
- If `--mlock` is ever added, `LimitMEMLOCK = "infinity"` is needed too
  (inferred from the unit, not reported).
- CUDA under `MemoryDenyWriteExecute` works for the llama-cpp module,
  which ships that way. PTX JIT is the case to watch, and default caps
  avoid it on sm_120.
- No `HF_TOKEN` is needed, because no repo used is gated.

**vLLM via container.**
- *Why not native:* it is broken. 26.11's 0.34.0 refuses to evaluate with
  `cudaSupport`, and the fix PR
  ([#572573](https://github.com/NixOS/nixpkgs/pull/572573)) is open.
- *Why not now:* the container route is ready, because `nvidia.nix`
  already enables `hardware.nvidia-container-toolkit`. But vLLM needs
  ≥R615 (the PTX crash above), and it only pays off for concurrency,
  NVFP4 checkpoints or the vLLM-optimised Arabic ASR models.
- *Next step:* after the driver move, run an upstream vLLM image with
  `--device nvidia.com/gpu=all`, using CDI names rather than `auto` mode,
  which fails on NixOS with "failed to locate versioned driver libraries"
  ([#572891](https://github.com/NixOS/nixpkgs/pull/572891)). Reboot after
  any driver change, because the CDI generator hits an NVML version
  mismatch otherwise
  ([#504939](https://github.com/NixOS/nixpkgs/issues/504939)).

## Bring-up checks for tonight

Run these on peacelily after the deploy. They use only synthetic prompts,
and the Mongo checks list names and counts, never content. `jq` is
assumed; if it is missing, use `nix shell nixpkgs#jq`.

**On first start, llama-swap downloads about 4 GB of resident models
before preload completes.** The 35B (22.85 GB) downloads on its first
request. `healthCheckTimeout = 600` may be too short for it on a slow
link. If it times out, re-send the request: the download resumes.

```bash
# 1. Units and the generated config
systemctl --failed
systemctl status llama-swap --no-pager | head -5
journalctl -u llama-swap -b --no-pager | grep -i -E 'preload|failed to fit|error' | tail -20
```

```bash
# 2. Seven models listed; the three residents preloaded and ready.
# This also proves hooks.on_startup.preload was recognised.
curl -s localhost:9292/v1/models | jq -r '.data[].id'
curl -s localhost:9292/running | jq
```

```bash
# 3. VRAM with only the residents loaded (expect about 5 GB, plus Whisper/Kokoro if running)
nvidia-smi --query-gpu=memory.used,memory.total --format=csv
nvidia-smi --query-compute-apps=pid,process_name,used_memory --format=csv
```

```bash
# 4. Embeddings: two vectors of the model's dimension (1024 for Qwen3-Embedding-0.6B)
curl -s localhost:9292/v1/embeddings -H 'Content-Type: application/json' -d '{
  "model": "qwen3-embedding:0.6b",
  "input": ["Instruct: Given a question, retrieve passages that answer it\nQuery: how do I restart a systemd service?",
            "Use systemctl restart followed by the unit name."]}' \
  | jq '.data | map(.embedding | length)'
```

```bash
# 5. Rerank: document 0 should score highest. If llama-swap returns 404,
# call the llama-server directly on its fixed port: localhost:8016/v1/rerank
curl -s localhost:9292/v1/rerank -H 'Content-Type: application/json' -d '{
  "model": "qwen3-reranker:0.6b",
  "query": "What is the capital of Egypt?",
  "documents": ["Cairo is the capital of Egypt.", "Paris is the capital of France.", "The Nile flows north."]}' \
  | jq '.results'
```

```bash
# 6. Title model: answers with no reasoning_content (thinking off) and stays resident
curl -s localhost:9292/v1/chat/completions -H 'Content-Type: application/json' -d '{
  "model": "qwen3.5:4b", "max_tokens": 32,
  "messages": [{"role": "user", "content": "Give a 4-word title for a chat about sourdough starters."}]}' \
  | jq '{content: .choices[0].message.content, reasoning: .choices[0].message.reasoning_content}'
```

```bash
# 7. The 35B with MTP: loads beside the residents, reports speed and draft stats
curl -s localhost:9292/v1/chat/completions -H 'Content-Type: application/json' -d '{
  "model": "qwen3.6:35b-a3b", "max_tokens": 1024,
  "messages": [{"role": "user", "content": "Write a Python function that parses ISO 8601 dates without libraries, plus unit tests."}]}' \
  | jq '.timings'
curl -s localhost:9292/running | jq          # residents still listed alongside the 35B
journalctl -u llama-swap -b --no-pager | grep -i -E 'mtp|draft|accept|fit' | tail -20
nvidia-smi --query-gpu=memory.used,memory.total --format=csv
```

The expected MTP numbers come from PR #22673, which reports about 72%
draft acceptance on Qwen3.6 at `--spec-draft-n-max 3`; expect it to be
somewhat lower at 2. The exact field names in `.timings` and in the log
lines were not verified for b9190, so grep broadly. If the log shows
"failed to fit params", something set `-ngl` or `--n-cpu-moe` by mistake.
On the `llama-cpp-1.1` branch the 35B sets both on purpose, so that
warning is expected for it alone.

Check 8, the MTP on/off comparison, runs the cached GGUF by hand with llama-swap
stopped. The residents are therefore not loaded, so compare the two runs
with each other, not with check 7. Run it as root: `doas bash mtp-ab.sh`.

```bash
#!/usr/bin/env bash
# 8. mtp-ab.sh: Qwen3.6-35B-A3B MTP on vs off, same flags otherwise. Run as root.
set -euo pipefail
systemctl stop llama-swap
trap 'systemctl start llama-swap' EXIT
gguf=$(find /var/cache/private/llama.cpp -iname '*Qwen3.6-35B-A3B*Q4_K_XL*.gguf' | head -1)
[ -n "$gguf" ] || { echo "35B GGUF not in the cache yet: run check 7 first" >&2; exit 1; }
echo "model: $gguf"
prompt='{"max_tokens":768,"messages":[{"role":"user","content":"Implement a binary search tree in Python with insert, delete and in-order traversal, with tests."}]}'
run() {
  local label=$1; shift
  llama-server -m "$gguf" --port 8099 --ctx-size 65536 --parallel 1 \
    --batch-size 2048 --ubatch-size 512 --threads 12 --jinja --flash-attn on \
    --cache-type-k q8_0 --cache-type-v q8_0 --no-webui \
    --gpu-layers 99 --n-cpu-moe 36 \
    --temp 0.6 --top-p 0.95 --top-k 20 --min-p 0 "$@" >"/tmp/mtp-$label.log" 2>&1 &
  local pid=$!
  for _ in $(seq 300); do curl -sf localhost:8099/health >/dev/null && break; sleep 2; done
  for _ in 1 2 3; do
    curl -s localhost:8099/v1/chat/completions -H 'Content-Type: application/json' -d "$prompt" \
      | jq -r --arg l "$label" '"\($l): gen \(.timings.predicted_per_second|floor) tok/s, prompt \(.timings.prompt_per_second|floor) tok/s"'
  done
  kill "$pid"; wait "$pid" || true
}
run mtp-off
run mtp-on --spec-type draft-mtp --spec-draft-n-max 2
run mtp-on3 --spec-type draft-mtp --spec-draft-n-max 3
grep -i -h accept /tmp/mtp-on*.log | tail -5
```

How to act on the result:
- If `mtp-on` is not clearly faster on generation, drop the two `--spec`
  flags from the entry. Prompt processing is expected to slow a little
  either way (PR #22673).
- If `mtp-on3` beats `mtp-on`, change `--spec-draft-n-max` to 3.

```bash
# 9. LibreChat uses the LibreChat database. Run after one login and one
# test chat; this lists names and counts only.
systemctl show librechat -p Environment | tr ' ' '\n' | grep MONGO_URI
nix shell nixpkgs#mongosh -c mongosh --quiet mongodb://localhost:27017 \
  --eval 'db.adminCommand({listDatabases: 1}).databases.forEach(d => print(d.name))'
nix shell nixpkgs#mongosh -c mongosh --quiet mongodb://localhost:27017/LibreChat \
  --eval 'db.getCollectionNames().forEach(c => print(c, db.getCollection(c).countDocuments()))'
# Expect a LibreChat db with users/conversations/messages, and no `test` db.
```

```bash
# 10. Prometheus scrapes the loaded llama-servers (residents up, unloaded models down)
curl -s localhost:9090/api/v1/targets \
  | jq -r '.data.activeTargets[] | select(.labels.job=="llama_cpp") | "\(.labels.instance) \(.health)"'
```

## Conclusion

For peacelily, the Nix ecosystem's state comes down to one mismatch.
llama.cpp, llama-swap and the cache infrastructure moved fast in 2026,
but on a stable channel the NVIDIA driver does not move with them unless
you update the lock or change releases. Everything worth taking that sits
above the driver line has been taken: a pure-Go proxy bump, config bugs
that had been silently costing VRAM and data hygiene, and a model set
that uses features b9190 already had. Everything below that line
(llama.cpp 1.x, newer Whisper, vLLM) is better taken as one 26.11 move
than as overlays that mix CUDA 13.5 binaries with an R595 driver.

The second lesson is about trust in tooling. llama-swap's non-strict YAML
let a dead `ttl` key sit unnoticed, and its `-validate` cannot catch a
misspelled key. A GGUF repo name looked right but lacked the MTP head
the plan depended on. Tonight's checks are therefore runtime checks, not
eval checks. In this stack, a passing `just check` shows the config
evaluates, not that it does what was intended.
