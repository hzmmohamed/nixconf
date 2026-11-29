# peacelily: model and service optimization (2026-11-29)

Measured on peacelily (Core Ultra 5 245K, 16 GB RAM, RTX 5060 Ti 16 GB at
180 W, PCIe Gen5 x8, llama.cpp b9190) on 2026-11-29: llama-bench, llama-server
runs with the llama-swap flags, a 10-turn OpenCode-style agent replay (12k
system prompt), perplexity, and a read-only audit of the other services.
Follows `2026-11-29-peacelily-16gb-ram.md`; the scheduling between agents and
models is in `2026-11-29-peacelily-agent-host.md` (PR #46).

## 1. The finding that matters: VRAM left by the resident set

Everything swapped in runs at whatever speed the always-loaded models leave
it. The 4B title model as it was configured (32k, ubatch 2048, 4 slots) took
**5.5 GB**; with the embedder and reranker (3.3 GB together) that was 8.8 GB
before any chat model loaded.

| swapped model, decode t/s | GPU to itself | embedder + reranker only | + small 4B (applied) | old resident set |
|---|---|---|---|---|
| 9B coder, 64k | — | 65–91 | **64–90, all on GPU** | 18–23 (spilled to CPU) |
| 9B coder with MTP | — | 108–113 | 109–112 (15.7 GB, fits) | — |
| 35B-A3B IQ3_XXS, 64k | **99–131**, 14.1 GB | 39–40 | ~21 | 16.5–17 |

The 35B's speed falls fast with each expert layer moved to the CPU: 104 t/s
with none, 71 with two, 37 with ten. Its first layers are the expensive ones.

## 2. llama.cpp's CPU backend had no AVX

nixpkgs builds llama.cpp with `GGML_NATIVE=OFF`, and because every Nix build
sets `SOURCE_DATE_EPOCH`, ggml's CMake then turns *off* every x86 extension
(`INS_ENB`): the CPU backend ran baseline SSE (its `system_info` line lists no
AVX). That path computes the 35B's expert layers that `--fit` leaves in RAM.
`ai-server.nix` now rebuilds b9190 with what the 245K has (AVX, AVX2, FMA,
F16C, BMI2, AVX-VNNI; no AVX-512) and only sm_120, built on peacelily in a
few minutes. Same placement, same model files, quiet GPU:

| | old build | AVX build |
|---|---|---|
| 35B, 20 expert layers on CPU: decode | 24.6 t/s | **52.9 t/s** |
| same: prefill 2048 | 865 t/s | 898 t/s |
| 35B, 30 expert layers on CPU: decode | 17.3 t/s | **43.8 t/s** |
| 0.6B embedder on the CPU, prefill 512, 6 threads | 102 t/s | **439 t/s** |

Weight repacking (default on) is slightly better than `--no-repack` (52.9 vs
47.2 t/s decode). With the embedder and reranker also off the GPU (3.1),
`--fit` keeps more expert layers on the GPU, so the deployed 35B should land
above 53 t/s (*est*; it was 17 before this report).

## 3. Applied (PR #27)

| change | measured effect |
|---|---|
| 4B: `--ctx-size 8192 --parallel 1 -b 512 -ub 512`, prompt cache 512 MiB / 4 checkpoints | 5.5 → ~3.6 GB VRAM; same titles and tool calls; the 9B coder back on the GPU (23 → 90 t/s). OpenCode's context limit for it is now 8192 |
| every chat entry: `--cache-ram 1024 --ctx-checkpoints 8` | the default (8 GiB, 32 checkpoints per slot) grew ~0.7 GB of RAM per long conversation (9B: 7.2 GB after 8); capped, ~2.1 GB with the same prompt reuse and speed |
| 9B chat entries: `--threads 14` (was 1) | no effect on the GPU; stops a crawl if `--fit` ever spills them |
| Prometheus: node exporter without its `systemd` collector (the systemd exporter covers it), 2 GB retention cap, self-scrape | ~40% fewer series |
| peacelily: `jq`, `python3`, `ethtool`, `iw` | for inspection over SSH |
| idle-stop ignores the resident models | they never unload, so peacelily could never count as idle |

Kept after testing: q8_0 KV (perplexity 7.052 vs 7.049 for f16), 12–14
threads on the 35B (6 pinned P-cores were ~20% slower), ngram-simple on the
35B (free on fresh text, −18% wall time on agent sessions),
`GGML_OP_OFFLOAD_MIN_BATCH` unset (64 made 32–63-token batches 3× slower),
`--n-cpu-moe`/`--fit` rather than hand-picked `-ot` layers (no gain), and the
35B's current ubatch 512 (the best `--fit` variant: 109 s for the replay
against 119–160 s).

## 4. For the user to decide

### 4.1 Where the resident models live (applied: B)

| option | 35B decode | cost |
|---|---|---|
| A. as now: embedder, reranker, 4B on the GPU | ~21 t/s | — |
| B. embedder + reranker on the CPU (`--gpu-layers 0`), 4B on the GPU | ~52–58 t/s *est* | queries 59 ms instead of 34; bulk embedding 4× slower; ~2.8 GB of RAM; CPU shared with the 35B's experts |
| C. all three residents on the CPU | ~100 t/s *est* (GPU to itself) | as B, plus ~3 GB RAM and slower titles (~20 t/s *est*, fine for 8-token titles); 16 GB of RAM gets tight next to agents |
| D. the 35B evicts the residents while it runs | 99–131 t/s measured | every title or embedding request evicts the 35B (~3 s reload of the small ones, a 35B reload after). OpenCode asks the 4B for a title each session, so this needs OpenCode's small model pointed elsewhere |

Nothing uses the embedder or reranker yet (Qdrant has no collections), so B
costs nothing today. **Applied** (the user agreed): both run with the GPU
hidden (`CUDA_VISIBLE_DEVICES=`), 6 threads, ~1.8 GB of RAM each; with the
AVX build a short query takes tens of ms and an 800-token chunk ~2 s.
Revisit C after the RAM upgrade (2×32 GB, `2026-11-29-peacelily-16gb-ram.md`).
The CPU-side estimates in this table predate the AVX build (section 2).

### 4.2 9B coder with MTP

`unsloth/Qwen3.5-9B-MTP-GGUF:UD-Q4_K_XL --spec-type draft-mtp
--spec-draft-n-max 2` (no ngram: the two together corrupt output on b9190):
+60–70% decode on fresh code (108–113 vs 67 t/s), but −35% prefill, +1.2 GB
VRAM and ~3 GB more host RAM. On the copy-heavy agent replay ngram was
slightly faster (28 vs 32 s). Worth it for chat-style coding; a wash for
OpenCode's edit loops. Not applied.

### 4.3 Smaller items

- `--no-mmap` on the 35B: +16–22% prefill with experts on the CPU, but locks
  ~3 GB of RAM. Only after 4.1 shrinks the CPU share.
- GPU power limit 150 W: decode is bandwidth-bound, so likely free; prefill
  pins at the 180 W cap and would lose a few % (not measured, needs root).
- Grafana memory trims (~100–150 MB): live off, no plugin preinstall,
  `GOMEMLIMIT`.
- Qdrant collection settings when the first one is created: in RAM at this
  size (~0.3 GB for 50k chunks), int8 quantization later.

## 5. Incidents and user steps

- **Hard hang at ~10:56**, during a 35B replay with experts split between CPU
  and GPU and VRAM at ~15.4 GB; back at 11:10 (watchdog). Nothing logged (no
  Xid, OOM, MCE or panic). If it recurs under 35B load:
  `journalctl -b -1 -p warning` and `nvidia-smi -q -d PERFORMANCE`.
- **Ethernet at 100 Mb/s**: the PHY downshifted (cable or port). Replace the
  patch cable; check with `cat /sys/class/net/enp130s0/speed`.
- **Leftovers to remove**: `/var/lib/wyoming` (removed services),
  `~/models` (~37 GB of benchmark downloads), `~/bench`, `~/prefetch-35b.*`.

## 6. Not tested

Qwen3.8-27B (download cut at 1.8/9.6 GB by the hang), 35B UD-Q3_K_XL,
Gemma 4 12B, the 9B entries with the vision projector, the reranker on the
CPU, option C end to end, many conversations on the 35B and 4B at once,
power-limit sweeps and RAM speed (both need root).

Raw data: `peacelily:~/bench/`.
