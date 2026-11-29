# Peacelily at 16 GB RAM: shrink the MoE, cap the rest

Research date 2026-11-29. Hardware as measured that day: Gigabyte Z890 GAMING
X WIFI7, Core Ultra 5 245K (14 cores, 6P + 8E), RTX 5060 Ti 16 GB, NVIDIA
driver 595.58, **15.7 GiB RAM and no swap**, 370 GB free on NVMe. Earlier plans
assumed 32 or 64 GB of RAM ([landscape](2026-11-29-local-ai-landscape.md),
[NixOS](2026-11-29-local-ai-on-nixos.md)). This report replaces their RAM
assumptions. Tags: **[meas]** means someone measured it (cited); **[est]** is
arithmetic from file sizes and model configs; **[1S]** means a single source.
Sizes are decimal GB from the Hugging Face tree API, fetched 2026-11-29.

## Executive summary

- **The `qwen3.6:35b-a3b` entry being deployed won't work properly on
  16 GB.** Its 22.85 GB UD-Q4_K_XL file gets about 8 GB of VRAM next to the
  resident models and audio. That leaves **about 15–18 GB of experts in
  RAM** [est]: roughly 16 GB with `--fit` on #27 (b9190), and about 18 GB
  with `--n-cpu-moe 36` on #37 (1.1.0). That is more than the whole machine
  has. It won't OOM, because the weights are mmapped clean pages. Instead it
  thrashes against NVMe at single-digit tok/s and evicts the page cache of
  every other service.
- **Recommended set now:** keep the same model and alias, but use the plain
  (non-MTP) **UD-IQ3_XXS (13.2 GB)** with `--gpu-layers 99 --n-cpu-moe 26`
  and no MTP. That puts **about 7 GB of experts in RAM** [est]. Measured on
  a 12 GB card, the same setup ran at 22.9 tok/s [meas, 1S]. Keep the
  Qwen3.5-9B entries, embedding, reranker, Whisper turbo and Kokoro on the
  GPU. Shrink the resident group's context and KV cache. The same entry
  works on both #27 and #37.
- **Small config changes protect RAM:** cap MongoDB's WiredTiger cache, which
  by default is about 7.4 GB on this box. Import the existing `memory-guard`
  feature for zram, systemd-oomd and a nix-daemon memory cap; #37 makes
  peacelily compile its own llama.cpp. Fix Whisper's `MemoryMax=16G`, which
  is meaningless on this box. Move Piper to the CPU.
- **The resident group is probably bigger than the "~5 GB" comment says.**
  Embedding and reranker each run 16k context with an f16 KV cache. From
  Qwen3-0.6B's shape, that is **about 1.9 GB of KV each** [est, unmeasured].
  Cutting them to 8k with q8_0 frees about 2.8 GB of VRAM. Check with
  `nvidia-smi` first.
- **RAM upgrade: worth it only as one matched 2×32 GB DDR5-6000 kit, and only
  if you want Q4-quality 35B-A3B or 120B-class MoEs.** The kit costs about
  $430–600 in the US and was listed at 53,500 EGP (out of stock) at Sigma on
  2026-11-29. Prices are 4–9× pre-shortage levels and still rising. The
  16 GB box runs a good set once the config is fixed. 2×16 GB is poor value.

## What breaks today

### The MoE entry needs more RAM than the box has, on either branch

All of the MoE arithmetic comes from the file size. Qwen3.6-35B-A3B has 40
layers and 256 routed experts, 8 of them active per token. Routed experts are
about 92% of the parameters [est, from
[config.json](https://huggingface.co/Qwen/Qwen3.6-35B-A3B/resolve/main/config.json)].
Unsloth's UD quants keep the non-expert tensors at about 2.3–2.8 GB at every
quant. So one layer's experts weigh about (file − 2.5 GB) / 40: **≈0.50 GB at
UD-Q4_K_XL and ≈0.27 GB at UD-IQ3_XXS** [est, sizes from the
[MTP repo tree](https://huggingface.co/api/models/unsloth/Qwen3.6-35B-A3B-MTP-GGUF/tree/main)
and the [plain repo tree](https://huggingface.co/api/models/unsloth/Qwen3.6-35B-A3B-GGUF/tree/main)].

`--n-cpu-moe N` keeps the experts of the first N layers on the CPU. Attention,
router and shared expert stay on the GPU
([HF MoE offload guide](https://huggingface.co/blog/Doctor-Shotgun/llamacpp-moe-offload-guide)).
Here is what each branch puts in RAM:

| Branch | Placement | Experts on GPU | Experts in RAM [est] | Fits 15.7 GiB beside ~5–8 GB of services? |
|---|---|---|---|---|
| #27 (b9190) | `--fit`, ~8.5 GB VRAM free for the model | ~8 layers | **~16 GB** | No, it thrashes |
| #37 (1.1.0) | `--n-cpu-moe 36` | 4 layers | **~18 GB** | No, it thrashes |

`--fit` sizes the model to VRAM. It knows nothing about page cache, so it
spills whatever doesn't fit onto the CPU no matter how much RAM there is.

The failure is slow rather than sudden. Since llama.cpp's mmap change, CPU
tensors are clean page-cache pages
([discussion #638](https://github.com/ggml-org/llama.cpp/discussions/638)),
and the kernel drops them instead of OOM-killing anything. One 16 GB box ran
a 176 GB GGUF at 0.05 tok/s with peak RSS 8.3 GB, because "the OS
successfully evict[ed] read-only GGUF pages" [meas, extreme case]
([HF forum](https://discuss.huggingface.co/t/i-ran-glm-5-1-754b-176gb-gguf-on-a-16gb-ram-apu-machine-heres-what-happened/176096)).
Expert reuse between tokens is weak: one test saw a 6% cache hit rate cold
and 42% after pre-warming [meas, 1S]. Page-faulting through mmap was measured
at about 377 MB/s [meas, 1S]
([llama.cpp #23324](https://github.com/ggml-org/llama.cpp/discussions/23324)).
So with even 30% of a 7 GB expert set evicted, each token pulls about 65 MB
from NVMe, which caps decode near 5 tok/s [est]. At a 16–18 GB deficit,
expect 1–2 tok/s. Meanwhile LibreChat, Qdrant and Prometheus lose their own
cached pages.

MTP makes this worse. The MTP head is one more MoE layer, adding 0.3–0.9 GB
of VRAM. Verifying 2–3 drafted tokens also touches the union of their
experts. The only offload measurement found used an 8 GB card with every
expert on the CPU. Against its baseline, n-max 2 ranged from +19% on math
to −26% on creative writing, and code came out −2%. The author's advice:
"use `--spec-draft-n-max 1`, leave it off by default" [meas, 1S]
([Ultramanmao v36.0](https://github.com/Ultramanmao/ai-pipeline-local/releases/tag/v36.0)).
Dropping MTP also removes the reason #37 had to switch to manual placement.
MTP + `--fit` with CPU offload crashes (#24117/#28172), and without MTP
that crash path is gone. Explicit placement is still recommended on both
branches, because it puts a fixed upper bound on RAM use.

### Two smaller thrash and fit risks

On #37, `jais3:7b` is Jais-3-7B Q4_K_M (5.59 GB). It uses plain full
attention, so its 32k q8_0 KV costs about 2.6 GB [est from
[config](https://huggingface.co/inception42/Jais-3-7B/raw/main/config.json)].
That makes about 9.5 GB in total, so `--fit` spills a few layers to the CPU.
It won't thrash, but it runs slower. At 16k context it fits on the GPU.

The `qwen3.5:9b` chat entries load the mmproj with `--ubatch-size 2048`, and
`--fit` may spill a layer or two of them. That costs a few hundred MB of RAM
and is harmless, but they run with `--threads 1`, which makes any spilled
layer slow.

### The resident group: per-model VRAM estimates

The config comment and the earlier reports put the resident group at
"~5 GB". The researchers in this round had two different figures for the
VRAM left for the swapped model. They agree once the title model is held
fixed:

- One researcher, with the 4B title model on the GPU: about 8.5 GB.
- The other: 8.7 GB with the 4B title model, and about 10 GB with a 2B title
  model.

Both totals assume about 1.1 GB each for the embedding model and the
reranker. Neither counted Piper, which runs on CUDA (`useCUDA = true`) and
so pays another CUDA context of roughly 0.3–0.5 GB [est].

Neither counted the KV cache either. Qwen3-Embedding-0.6B has 28 layers and
8 KV heads × 128 dims
([config](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B/raw/main/config.json)).
It uses causal, last-token pooling, so llama.cpp allocates a KV cache: about
112 KiB per token at f16. At the configured `--ctx-size 16384`, that is
**≈1.9 GB per model** [est, my arithmetic, not measured]. The reranker
shares the architecture. If llama.cpp allocates it this way, the resident
group as configured is closer to 7–9 GB. The slot left for the swapped model
would then be about 5–7 GB, which is too small even for the 9B coder at 64k.

The first `nvidia-smi --query-compute-apps=pid,process_name,used_memory
--format=csv` after the deploy settles this, and the fix is cheap either way.

## Recommended set on 16 GB, with the arithmetic

The design keeps every service the brief requires on the GPU: the coding
sub-agent, general/Arabic chat, titles, resident embedding and reranker,
Whisper turbo and Kokoro. It shrinks the residents, and it chooses the MoE
quant so that the experts in RAM stay below about 7 GB.

### Reconciling the two placement strategies

One researcher favoured the MoE at UD-IQ3_XXS with `--n-cpu-moe ~25`.
The other favoured going VRAM-only with Qwen3.8-27B or Gemma 4. Both are
right, under different constraints.

The 16 GB RAM limit argues *for* VRAM-only models. Qwen3.8-27B's ISTA
GSQ-RCO IQ3_XXS (10.09 GB) puts nothing in RAM and is close to lossless on
the quantizer's own evaluation: LCB v6 84.57 vs 85.71 for BF16 [1S,
self-reported]
([ISTA-DASLab card](https://huggingface.co/ISTA-DASLab/Qwen3.8-27B-GSQ-RCO-GGUF)).
It also beats the 35B-A3B on agentic benchmarks: Terminal-Bench 2.1 73.0
([Qwen3.8-27B card](https://huggingface.co/Qwen/Qwen3.8-27B)), against
Terminal-Bench 2.0 51.5 for the 35B-A3B
([Qwen3.6-27B card](https://huggingface.co/Qwen/Qwen3.6-27B)). The two
figures come from different Terminal-Bench versions, so they are not
directly comparable.

But the 27B needs about 12.5 GB of VRAM at 32k context [est]. That fits
only if Whisper, Kokoro and the title model all leave the GPU, which breaks
the "same GPU" requirement.

The MoE meets every requirement and pays for it in RAM. So it is the
default now. Plan the 27B as an A/B test that runs with the audio services
on the CPU. RAM-wise that path is actually fine on 16 GB.

Gemma 4 26B-A4B QAT Q4_K_XL (14.25 GB) has the same problem as the 35B at a
smaller size. With about 9 GB of VRAM it would put about 4–5 GB of experts
in RAM [est]. It is a reasonable alternative MoE, but it has no KLD data and
belongs to a different family. Keep it in reserve.

Nemotron 3.5 Lightning is out: no GGUF is smaller than 18.8 GB
([bartowski tree](https://huggingface.co/api/models/bartowski/NVIDIA-Nemotron-3.5-Lightning-30B-A3B-GGUF/tree/main?recursive=1)).

### Why IQ3_XXS

On Unsloth's Qwen3.5-35B-A3B table (same size and architecture, dated
2026-03-05), mean KLD roughly doubles at each step down: 0.014 at Q4_K_XL,
0.031 at Q3_K_XL, 0.050 at IQ3_XXS and 0.097 at Q2_K_XL. The 99.9% tail
grows 0.41 → 0.95 → 1.53 → 2.91. Unsloth calls keeping the experts "at
around iq3_xxs" the "best compromise"
([Unsloth benchmarks](https://unsloth.ai/docs/models/qwen3.5/gguf-benchmarks)).

No Qwen3.6 per-quant KLD has been published; Qwen3.5 is the proxy.

UD-Q3_K_XL (16.8 GB) would need about 10 GB of experts in RAM, which
doesn't fit. Q2-class quants fit entirely on the GPU only if the audio
services move off it, and their tails are bad for tool calls.

### VRAM budget (decimal GB; usable card ≈16.8 GB) [est unless marked]

| Process | As configured | Proposed | Change |
|---|---|---|---|
| Embedding 0.6B Q8_0 | ~2.9 (16k f16 KV) | ~1.7 | ctx 8192, q8_0 KV, ubatch 4096 |
| Reranker 0.6B Q8_0 | ~2.9 | ~1.7 | same |
| Title Qwen3.5-4B Q4_K_M | ~3.7 (32k ctx, ub 2048) | ~3.2 | ctx 8192, ubatch 512 |
| faster-whisper turbo int8_float16 | ~1.5 (config comment) | ~1.5 | — |
| Kokoro (PyTorch CUDA) | ~0.7–1.0 | ~0.7–1.0 | — |
| Piper (CUDA) | ~0.3–0.5 | 0 | `useCUDA = false` |
| **Residents + audio** | **~12 (as computed) / ~8.5 (as the researchers assumed)** | **~9** | |
| **Swap slot, after a 0.5 GB margin** | **~4–8** | **~7.5–8** | |

With `qwen3.5:2b` (Q4_K_M, 1.28 GB) as the title model instead of the 4B,
the slot grows by about 1.3 GB to about 9 GB. Weigh that against title
quality in Arabic.

### What goes in the slot [est]

| Entry | File | VRAM | RAM experts | Expected decode |
|---|---|---|---|---|
| `qwen3.6:35b-a3b` UD-IQ3_XXS, `--n-cpu-moe 26`, 64k q8_0 | 13.21 GB | ~2.5 non-expert + 14 layers × 0.27 + 0.7 KV + ~1.1 compute/context ≈ 8.1 | **26 × 0.27 ≈ 7.0 GB** | 20–35 tok/s. The [RTX 3060 run at ncmoe 25](https://jeanfbrito.github.io/posts/running-qwen3.6-35b-moe-rtx3060-ncmoe/) used 7.1 GB VRAM and 7.7 GB RAM at 22.9 tok/s [meas, 1S] |
| `qwen3.5:9b-coding` UD-Q4_K_XL, 64k q8_0 | 5.97 GB | ~8.0 | ~0 (`--fit` may spill a little) | ~50–60 tok/s |
| `qwen3.5:9b` / `-nothinker` + mmproj, 32k | 5.97 GB + mmproj | ~8.5 | <0.5 GB | ~50 tok/s |
| `jais3:7b` (#37) Q4_K_M at **16k** | 5.59 GB | ~8.0 | 0 | ~50 tok/s |

Each 5 layers moved to the CPU costs about 1.8 tok/s and frees about
1.2 GB of VRAM [meas at IQ3_XXS, 1S, same 3060 post]. So once the real
slot is known, lower `--n-cpu-moe` in steps of 2. Stop when `nvidia-smi`
shows less than about 0.8 GB free with Whisper and Kokoro warm after a
request. At about 9 GB of slot, the value lands around 22 (≈6 GB in RAM)
[est].

Gemma 4 12B (Google QAT Q4_0, 6.98 GB; MMMLU 83.4 against 81.2 for
Qwen3.5-9B) is the best Arabic and general candidate that fits the slot.
Sources: [Gemma 4 12B card](https://huggingface.co/google/gemma-4-12B-it),
[Qwen3.5-9B card](https://huggingface.co/Qwen/Qwen3.5-9B). It came out on
2026-06-03, after b9190 (2026-05-16), so trial it on #37 only unless b9190
is shown to load it.

### RAM budget (15.7 GiB ≈ 16.9 GB) [est, typical RSS, none measured on peacelily]

| Item | Today (uncapped) | Proposed |
|---|---|---|
| Kernel, NixOS base, Tailscale, SSH | ~1.0 | ~1.0 |
| MongoDB | up to ~7.4 of WiredTiger cache + overhead | ~0.8 (cache 0.5 GB) |
| LibreChat (Node) | ~0.5 | ~0.5 |
| Qdrant (small collection) | ~0.3 | ~0.3 |
| Prometheus + Grafana | ~0.5 | ~0.5 |
| faster-whisper host RSS (CUDA libs) | ~1.2 | ~1.2 |
| Kokoro host RSS (PyTorch) | ~1.5 | ~1.5 |
| Piper, openWakeWord | ~0.4 | ~0.5 (Piper on CPU) |
| 4 llama-server processes, excluding mmapped weights | ~1.2 | ~1.2 |
| **Services subtotal** | **~6.5–13** | **~7.5** |
| MoE experts in page cache | 16–18 | **≤7.0** |
| **Total** | **23–31: thrash** | **~14.5, with ~2 GB margin plus zram** |

The 7.4 GB MongoDB figure is the documented default cache of "50% of (RAM −
1 GB)" ([MongoDB WiredTiger docs](https://www.mongodb.com/docs/manual/core/wiredtiger/)).
It only fills as data is read. A personal LibreChat database is small, so
in practice the risk is moderate. A cap is still free insurance.

### Why "6.4 GB of RAM" and "16 GB of RAM" are both right

The RAM researcher cited 6.39 GB of RAM for Qwen3.6-35B-A3B UD-Q4_K_M with
`--n-cpu-moe 13` on a 5060 Ti
([modelvram guide](https://modelvram.com/llm-vram-calculator/moe-offload-guide/)).
The earlier landscape report's source shows the same setup at 15.8 GiB of
VRAM
([dev.to](https://dev.to/donald_lee_707b59c456e304/how-to-pick-n-cpu-moe-in-llamacpp-qwen36-35b-a3b-on-12-16-and-24-gb-gpus-43f3)).
In that setup the MoE owns the whole card.

On peacelily the residents and audio take 8–12 GB, so the MoE gets 4–8 GB.
The experts of 23–36 layers then spill instead of 13. Same file, same quant:
**RAM needed ≈ file size − VRAM left for the model + about 1 GB**. The
6.4 GB figure only holds if the residents and audio leave the GPU.

### Proposed entries (PROPOSALS, not applied; measure before committing)

For **#27 (b9190, `local-ai-research`)**:

```nix
# PROPOSAL. Plain repo, no MTP: MTP costs ~0.9 GB VRAM (≈3 expert layers)
# and helps little with CPU experts. 26 of 40 layers' experts on the CPU:
# ≈7 GB in page cache, the safe ceiling on 15.7 GiB. Lower --n-cpu-moe
# while nvidia-smi shows >0.8 GB free with Whisper/Kokoro warm.
"qwen3.6:35b-a3b" = mkModel 8013 ([
    "-hf unsloth/Qwen3.6-35B-A3B-GGUF:UD-IQ3_XXS"
    "--no-mmproj"
    "--ctx-size 65536"
    "--parallel 1"
    "--batch-size 2048"
    "--ubatch-size 512"
    "--threads 12" # benchmark 6 (P-cores only) vs 12 vs 14 with llama-bench
    "--gpu-layers 99"
    "--n-cpu-moe 26"
    "--temp 0.6"
    "--top-p 0.95"
    "--top-k 20"
    "--min-p 0"
  ]
  ++ chatFlags); # keeps --spec-type ngram-simple (no VRAM cost)

# PROPOSAL: residents. q8_0 KV and 8k context: ~1.9 -> ~0.5 GB KV each [est].
# Inputs must still fit one ubatch: 4096 tokens is plenty for RAG chunks.
"qwen3-embedding:0.6b" =
  mkModel 8015 [
    "-hf Qwen/Qwen3-Embedding-0.6B-GGUF:Q8_0"
    "--embeddings"
    "--pooling last"
    "--ctx-size 8192"
    "--parallel 2"
    "--batch-size 4096"
    "--ubatch-size 4096"
    "--flash-attn on"
    "--cache-type-k q8_0"
    "--cache-type-v q8_0"
    "--gpu-layers 99"
  ]
  // {ttl = 0;};
# "qwen3-reranker:0.6b": the same five changes (ctx 8192, batch/ubatch 4096,
# flash-attn, q8_0 K/V).
# "qwen3.5:4b": "--ctx-size 8192" and "--ubatch-size 512"; also lower the
# context limit in agent-opencode.nix ("qwen3.5:4b" = model ... 32768 -> 8192).
```

For **#37 (1.1.0, `llama-cpp-1.1`)**, use the same `qwen3.6:35b-a3b` entry,
replacing its `--n-cpu-moe 36` and both `--spec-*` flags. With MTP gone,
#28172 no longer applies, but the explicit placement stays for the RAM bound.
Also make these changes:

```nix
# PROPOSAL: 16k keeps Jais-3's plain-GQA KV (~1.3 GB q8_0) on the GPU.
"jais3:7b" = mkModel 8017 ([
    "-hf IFM/Jais-3-7B-GGUF:Q4_K_M"
    "--ctx-size 16384"
    "--batch-size 2048"
    "--ubatch-size 2048"
    "--threads 1"
  ]
  ++ chatFlags);
# Optional MTP trial on 1.1.0 only, after the plain entry is measured:
# unsloth/Qwen3.6-35B-A3B-MTP-GGUF:UD-IQ3_XXS (14.07 GB), --n-cpu-moe 28,
# --spec-type draft-mtp --spec-draft-n-max 1 (drop ngram-simple).
# Keep it only if llama-bench beats the plain entry on code prompts.
```

### Host-level proposals (both branches)

```nix
# PROPOSAL, ai-server.nix: MongoDB holds only LibreChat's small DB.
services.mongodb.extraConfig = ''
  storage.wiredTiger.engineConfig.cacheSizeGB: 0.5
'';

# PROPOSAL, ai-server.nix: on a 15.7 GiB box the old limits never trigger.
# Measure the real RSS first (systemd-cgtop).
systemd.services.wyoming-faster-whisper-english.serviceConfig = {
  MemoryHigh = "2G";
  MemoryMax = "3G";
};

# PROPOSAL: Piper on the CPU (fast enough for HA; frees a CUDA context).
services.wyoming.piper.servers.english.useCUDA = false; # then drop the DeviceAllow override

# PROPOSAL, hosts/peacelily/configuration.nix: reuse the existing feature.
# zram 50% + swappiness 100 + systemd-oomd + nix-daemon MemoryMax 75%.
# The desktop parts are gated on preferences.desktop.enable.
imports = [ self.nixosModules.memory-guard ];
```

zram earns its place even though it can't hold the weights. The GGUF pages
are clean file pages: they are dropped and re-read, never swapped.
Quantized weights also compress poorly. What zram does is push cold
anonymous memory (idle MongoDB, Node, Grafana, Python heaps) out of the way,
which leaves more page cache for the experts [est]. Don't use `--mlock` or
`--no-mmap`. With no headroom, both turn "slow" into OOM kills [est].

A disk swapfile isn't needed behind zram. The nix-daemon cap matters
because #37 sets `buildOnTarget` for peacelily, so its own nvcc build of
llama.cpp runs next to the AI services. If the build still OOMs, add
`nix.settings.cores = 6` [est].

## What more RAM unlocks

All of the following are estimates for a 2-stick DDR5-6000 kit and today's
VRAM split, unless marked.

| RAM | MoE coding model | Biggest models | Other effects |
|---|---|---|---|
| **16 GB (now)** | 35B-A3B UD-IQ3_XXS, ~7 GB of experts in RAM | ~35B MoE at 3-bit | Tight. Needs the caps above |
| **32 GB** | 35B-A3B **UD-Q4_K_XL** with ~16 GB of experts in RAM (KLD 0.014 vs 0.050). The 3060 report ran ncmoe offload on 31 GB [meas] | Same class | Whisper and Kokoro can move to the CPU, so the Qwen3.8-27B profile no longer costs RAM headroom. gpt-oss-120b still doesn't fit (≈46 GB of experts) |
| **64 GB** | 35B-A3B Q5/Q6 | **gpt-oss-120b** at ~20–30 tok/s [est; one owner measured 25–30 tok/s at DDR5-6000 against 10–11 at an accidental 2000 MT/s with a 12 GB card, [carteakey](https://carteakey.dev/blog/local-inference/optimizing-gpt-oss-120b-local-inference/)]. Qwen3.5-122B-A10B Q4 needs ≈50 GB of RAM ([modelvram](https://modelvram.com/llm-vram-calculator/moe-offload-guide/)), tight, ~10–15 tok/s [est] | Ample page cache for everything |
| **96 GB** (2×48) | — | 120B-class at Q5/Q6, long context, two big models cached | Lowest price per GB found |

The 64 GB step changes the most, because it brings in a new class of
models. 32 GB buys a quality step on the model you already run.

## Buying guide

**Check what is installed first.** On peacelily:

```bash
doas "$(nix build --no-link --print-out-paths nixpkgs#dmidecode)/bin/dmidecode" -t memory \
  | grep -E 'Locator|Size|Speed|Configured Memory Speed|Part Number|Manufacturer|Rank'
```

If it shows a single 16 GB stick, the box is running **single-channel**.
That halves the bandwidth CPU experts depend on, and it is a reason on its
own to buy a 2-stick kit. Also check that `Configured Memory Speed` matches
the kit's rating. Gigabyte's "Auto" runs DDR5 at JEDEC speed until XMP is
enabled. carteakey's 3× MoE slowdown came from exactly this.

**Buy two sticks, not four.** The board takes 4 DIMMs and up to 256 GB
([Gigabyte spec via search extract; the page returned 403](https://www.gigabyte.com/Motherboard/Z890-GAMING-X-WIFI7/sp)).
But Arrow Lake is officially rated DDR5-5600 for UDIMMs and 6400 for
CUDIMMs at one DIMM per channel. With four DIMMs the rating drops to
4800 for single-rank and 4400 for dual-rank modules
([Tom's Hardware](https://www.tomshardware.com/pc-components/ram/intel-arrow-lake-refresh-cpus-arrive-with-native-ddr5-7200-cudimm-support-12-5-percent-higher-speeds-than-initial-arrow-lake-chips),
snippet only). A 285K owner's four DDR5-6400 sticks would only boot at
6000 [1S]
([Intel Community](https://community.intel.com/t5/Mobile-and-Desktop-Processors/DDR5-4-DIMMs-6400-Mt-s-possible-on-285k/m-p/1680477)).

Four dual-rank sticks at 4400 have about 27% less bandwidth than two
sticks at 6000 (70.4 vs 96 GB/s theoretical) [est]. **Don't mix the old
16 GB with a new kit.** Mixed density and rank at 2DPC risks memory-training
failures. In the shortage the old sticks have resale value: sell them or
keep them as spares. Buy **DDR5-6000 CL30–36 with XMP**. CUDIMM or
DDR5-8000 gives up to about 33% more bandwidth, but it mostly comes in
2×16 or 2×24 kits, costs much more, and no Egyptian listing was found.

**Prices and the spike context:**

| Market | Kit | Price | Date / status |
|---|---|---|---|
| US | 2×16 GB DDR5 | $297 ($18.56/GB) | 2026-11-16, [capitalandcompute](https://capitalandcompute.net/memory-prices/ddr5/) |
| US | **2×32 GB DDR5** | **$429–600** ($13.41–18.75/GB) | same |
| US | 2×32 GB DDR5-6000 | from $439; 64 GB ~$947 at the top end | 2026-11-23, [shattered.io](https://shattered.io/ddr5-ram-price-surge-32gb-439-cyber-monday-nvme-ssd-nov-28/) (snippet) |
| US | 2×48 GB DDR5-6000 | $850–945 | [Newegg](https://www.newegg.com/corsair-vengeance-96gb-ddr5-6000-cas-latency-cl36-desktop-memory-gray/p/N82E16820982271) (snippet, listing date unclear) |
| US | 2×64 GB DDR5 | $1,360 | 2026-11-16, capitalandcompute |
| Egypt | **TEAM T-Force Delta 2×32 GB DDR5-6000 CL38** | **53,500 EGP, out of stock** | live page fetched 2026-11-29, [Sigma](https://www.sigma-computer.com/en/item?id=8124) |
| Egypt | 2×16 GB DDR5-6000/6800 | 18,500–26,500 EGP | [CompuMarts](https://www.compumarts.com/products/crucial-pro-ddr5-32gb-6000mhz-cl36-egypt) search snippets only (site rate-limited), unverified |

Sigma search snippets showing 12–14k EGP for 64 GB are a stale pre-spike
cache. The live page is about 4.2× higher.

The market context: US DDR5 averaged about $19–20/GB in late November 2026,
against $8.10/GB for DDR4, and was "still rising in November". Retail rose
about 4–5× from mid-2025 to mid-2026. TrendForce expects contract prices to
keep rising through 2026, with no relief forecast before 2027–28
([capitalandcompute](https://capitalandcompute.net/memory-prices/ddr5/)).
In the EU, prices rose 8.6% month on month into November. The cheapest
2×48 GB kit costs 9.1× its pre-crisis price
([Guru3D](https://www.guru3d.com/story/eu-ddr5-retail-prices-climb-again-with-highcapacity-kits-near-nine-times-baseline/),
snippet).

Unusually, bigger kits are cheaper per GB, so 2×16 GB is the worst buy. At
an assumed 48–50 EGP/USD (rate not checked), Sigma's 53,500 EGP is about
$1,070–1,115, roughly twice the US price [est]. Waiting isn't forecast to
help. That is a forecast, not a fact.

**Verdict.** Don't buy RAM to make the current plan work: the fixed 16 GB
config runs every required service. Buy **2×32 GB DDR5-6000** only if you
want one of these:

- gpt-oss-120b- or 122B-class models.
- Q4 rather than IQ3 quality on the 35B coder.
- Room to run the Qwen3.8-27B profile with the audio services on the CPU.

Buy it from a stocked listing, and check it with `dmidecode` after
installing.

## Ranked next steps

1. **Before or right after the deploy, measure.** Run `doas dmidecode -t
   memory` (stick count, channel mode, configured speed) and `free -h`. Load
   only the residents, then run `nvidia-smi --query-compute-apps=pid,process_name,used_memory --format=csv`.
   That shows whether the embedding and reranker KV really is about 1.9 GB
   each.
2. **Replace the `qwen3.6:35b-a3b` entry** on #27, and the same entry on
   #37, with the UD-IQ3_XXS `--n-cpu-moe 26` proposal. This is the one
   change without which the deploy thrashes. The alias is unchanged, so
   OpenCode and LibreChat need no edits.
3. **Shrink the residents.** Give embedding and reranker q8_0 KV at 8k, and
   the title model 8k with ubatch 512, plus the matching OpenCode limit.
   Move Piper to the CPU.
4. **Protect RAM.** Cap the MongoDB cache at 0.5 GB, import `memory-guard`,
   and set Whisper's MemoryHigh/Max to measured values.
5. **Tune.** Lower `--n-cpu-moe` while VRAM headroom holds. Run `llama-bench`
   with `-ncmoe` and `--threads` 6/12/14. Watch `free` while running a
   Whisper call and a Qdrant query at the same time.
6. **Trials:** Gemma 4 12B QAT and Jais-3-7B at 16k for Arabic (#37). Then
   Qwen3.8-27B ISTA IQ3_XXS with the audio services on the CPU, against the
   IQ3 MoE on real OpenCode tasks.
7. **RAM decision**, after step 6 shows whether Q4 or 120B-class models are
   actually wanted.

## Gaps

- **Nothing here was measured on peacelily.** The VRAM of Whisper turbo,
  Kokoro and Piper, the per-service RSS, and the embedding and reranker KV
  allocation are all estimates.
- The roughly 1.9 GB embedding KV figure is my own arithmetic from the model
  config, made after the research round. Neither researcher checked it, and
  llama.cpp's allocation for pooled embedding models wasn't verified in
  source.
- No published Qwen3.6-35B-A3B per-quant KLD; Qwen3.5 is the proxy. There
  is also no measurement of MTP with *partial* offload on a 16 GB card.
- No peacelily-identical benchmark (245K + 5060 Ti + DDR5). The 22.9 tok/s
  anchor is a 3060 on DDR4 [1S].
- Gemma 4 12B support in b9190 is unknown.
- `--fit`'s margin flag was not checked against b9190 or 1.1.0, so how much
  headroom `--fit` leaves for Whisper and Kokoro's runtime buffers is
  unknown.
- The board's QVL and 2DPC table were not retrieved (Gigabyte returned 403).
  Arrow Lake 2DPC speeds come from press snippets.
- Egypt has no confirmed in-stock 2×32 or 2×48 kit, and El Badr and
  Amazon.eg weren't checked. The EGP/USD rate wasn't verified.
