# Local AI since Qwen 3.5: what to change on peacelily

> **Follow-up:** Nix side, corrections and what was applied: [2026-11-29-local-ai-on-nixos.md](2026-11-29-local-ai-on-nixos.md). The "Recommended model set" sketch below was superseded by what was applied there (commit `6aea625`).

2026-11-29. A research synthesis covering Qwen 3.5 (February 2026) through
today. It was written for peacelily (Core Ultra 5 245K, RTX 5060 Ti 16 GB,
Blackwell sm_120, one NVMe, RAM unknown) and butternut (RTX 3050, small
VRAM). It builds on the current stack in
`modules/nixos/features/ai-server.nix`. Sources are web pages read on
2026-11-29, plus local `nix eval` of this flake's pinned inputs (nixos-26.05
locked 2026-11-22, nixos-unstable locked 2026-11-21). Every claim carries
the source's date where it had one. These labels are used throughout:
**[single]** means one community post or one person's benchmark,
**[aggregator]** means an SEO or "best of" site, **[vendor]** means the
vendor's own numbers, and **[est]** means a speed or size that someone
estimated rather than measured. Nothing here has been run on peacelily
yet. The `.nix` sketches are proposals for you to decide on. None has been
applied.

## Executive summary

**Biggest win: replace Qwen3.5-35B-A3B with Qwen3.6-35B-A3B.** It is the
same size and architecture, so it fits exactly as today. Officially it
scores +3.4 on SWE-bench Verified (73.4 vs 70.0) and +11 on Terminal-Bench
2.0 (51.5 vs 40.5). It also ships MTP heads, and the llama.cpp pinned in
nixos-26.05 (b9190) can already use them
([HF card](https://huggingface.co/Qwen/Qwen3.6-35B-A3B);
[PR #22673, merged 2026-05-16](https://github.com/ggml-org/llama.cpp/pull/22673)).

**Small models have not moved much.** Qwen3.5-9B is still the top
sub-10B pick as of 2026-11-13 [aggregator], and no Qwen3.6 or Qwen3.8 model
under 10B was found
([llmreference](https://www.llmreference.com/best/small)).

**The quality ceiling on 16 GB rose to Qwen3.8-27B** (dense, Apache 2.0,
2026-08). It only fits at about 3-bit, but one 5060 Ti owner reports about
46 tok/s at 64K context with MTP [single]
([club-5060ti](https://github.com/5p00kyy/club-5060ti)).

**Speech changed the most.** Three 2026 Arabic ASR models beat Whisper by a
wide margin on Egyptian and on Arabic-English code-switching. None of them
emits Arabic word timestamps, so the diary pipeline needs a separate
alignment pass.

**Retrieval also changed.** Qwen3-Embedding-0.6B and Qwen3-Reranker-0.6B
explicitly cover Egyptian Arabic and run on llama.cpp. They should replace
today's embeddinggemma-300M before any diary index is built.

**Runtimes: stay on llama.cpp + llama-swap.** vLLM in 26.05 refuses to
evaluate (marked insecure), and SGLang still breaks on sm_120. The urgent
fix is packaging: llama-swap 224 is about 50 releases behind and lacks the
2026-11-27 security fix.

**RAM:**
- **32 GB** is enough for everything recommended here.
- **64 GB** is mainly needed for the 120B-class MoEs (gpt-oss-120b and
  similar) at an estimated 12–20 tok/s [est]. It also keeps two MoE files
  in the page cache, so swaps between them are fast.

## 1. LLMs: one real upgrade, one quality option, small models unchanged

### Qwen successors: 3.6 is the drop-in, 3.8-27B the dense ceiling, Qwen 4 closed

**Qwen3.5 release dates.** The family launched on 2026-02-16 with the
397B-A17B ([Alibaba Cloud](https://www.alibabacloud.com/blog/qwen3-5-towards-native-multimodal-agents_602894);
[Simon Willison, 2026-02-17](https://simonwillison.net/2026/Feb/17/qwen35/)).
The 27B, 35B-A3B and 122B-A10B followed on 2026-02-24
([VentureBeat](https://venturebeat.com/technology/alibabas-new-open-source-qwen3-5-medium-models-offer-sonnet-4-5-performance)).
The small dense sizes (0.8B to 9B) came out around 2026-03-02 [aggregator]
([aireleasetracker](https://aireleasetracker.com/model/qwen/qwen3.5)).

**Qwen3.6-35B-A3B.** The notes disagree on its release date:
- **2026-04-16** is when it appeared on Hugging Face and ModelScope, per
  the research notes on the model card
  ([HF card](https://huggingface.co/Qwen/Qwen3.6-35B-A3B)).
- **2026-04-02** is when it was "open-sourced", per a secondary summary
  ([NYU Shanghai RITS](https://rits.shanghai.nyu.edu/ai/qwen3-6-35b-a3b-alibaba-open-sources-a-frontier-class-agentic-coder/)).

Either way it is April 2026.

What the card says:
- **Architecture:** Gated DeltaNet + Gated Attention hybrid, 256 experts
  (8 routed + 1 shared), 3B active.
- **Context:** 262,144 tokens natively.
- **Thinking:** on by default (`enable_thinking: False` turns it off).
- **Recommended sampling:** temperature 0.6 for coding, top_p 0.95.

Its official comparison with the model you run today:

| Benchmark (official card) | Qwen3.6-35B-A3B | Qwen3.5-35B-A3B | Gemma 4 31B |
|---|---|---|---|
| SWE-bench Verified | 73.4 | 70.0 | 52.0 |
| Terminal-Bench 2.0 | 51.5 | 40.5 | 42.9 |
| LiveCodeBench v6 | 80.4 | 74.6 | 80.0 |
| TAU-bench | 67.2 | 68.9 | 67.5 |
| MMLU-Pro | 85.2 | 85.3 | 85.2 |

Source: [HF card](https://huggingface.co/Qwen/Qwen3.6-35B-A3B) [vendor].
One aggregator attributes the 73.4 to Qwen3.5. That looks like a mix-up;
the card says 70.0
([Codersera](https://codersera.com/blog/qwen-3-5-complete-guide-2026/)).

**Qwen3.6-27B** came out on 2026-04-22. An aggregator gives it 77.2 on
SWE-bench Verified, a figure not checked against the card
([Codersera](https://codersera.com/blog/qwen-3-5-complete-guide-2026/)
[aggregator]).

**Qwen3.8-27B** is a dense vision-language model with 262K context, under
Apache 2.0. It reached Hugging Face around 2026-08-14 ([QwenLM/Qwen3.8](https://github.com/QwenLM/Qwen3.8);
[The Decoder](https://the-decoder.com/alibabas-qwen-team-releases-qwen-3-8-models-with-open-weights-under-the-apache-2-0-license/)).
Reported scores [aggregator, not confirmed on the card]
([Codersera](https://codersera.com/blog/qwen-3-5-complete-guide-2026/)):

| Metric | Qwen3.8-27B | Qwen3.5-9B |
|---|---|---|
| SWE-bench **Pro** | 61.7 | — |
| LiveCodeBench v6 | 90.3 | — |
| Artificial Analysis Index v4.3.2 | 33.7 | 13.3 |

The giant Qwen3.8-2.4T-A95B also has a date conflict: 2026-08-12 per
Codersera, 2026-08-13 per
[NYU RITS](https://rits.shanghai.nyu.edu/ai/qwen3-8-2-4t-a95b-alibaba-open-weights-its-max-tier-flagship/).
It is irrelevant locally either way.

**Qwen 4.** It was announced at Apsara on 2026-09-22 with an open 27B
promised. As of mid-November, Qwen4-Max is out but the open 27B has "no
weights, no model card, and no date" [aggregator]
([Digital Applied](https://www.digitalapplied.com/blog/qwen-closed-flagship-pivot-open-weight-retreat-2026)).
Qwen3.7-Max (2026-05-20) is closed.

### Other vendors: few new mid-size MoEs fit this box

Most big 2026 open releases are far too large for 16 GB VRAM + 64 GB RAM.
That includes DeepSeek V4/V4.1, GLM-5.x, Kimi K3, MiniMax M3, MiMo-V2.6-Pro,
Hunyuan Hy4 and Step 5, all 284B to 2.8T total parameters [aggregator]
([geotoolbox, 2026-11-08](https://geotoolbox.ai/blog/best-open-source-llms);
[OpenRouter, June 2026](https://openrouter.ai/blog/insights/the-open-weight-models-that-matter-june-2026/)).

The ones that matter:

**Gemma 4** (April 2026, Apache 2.0). Sizes are E2B, E4B, 26B-A4B and 31B,
plus a **12B released on 2026-06-03**. The 12B is encoder-free, takes
image and native audio input, and Google pitches it as "performance nearing
the 26B MoE at less than half the memory" [vendor]
([Google blog](https://blog.google/innovation-and-ai/technology/developers-tools/introducing-gemma-4-12b/)).

**NVIDIA Nemotron 3.5** comes in two MTP-equipped MoEs with up to 1M
context ([NVIDIA research page, dated 2026-10-14](https://research.nvidia.com/labs/nemotron/Nemotron-3.5-Super-and-Lightning/)):
- **Lightning 30B-A3B.** One aggregator dates it 2026-08-11; NVIDIA's
  page is dated 2026-10-14. Treat the August date as unverified. Its
  NVFP4 card shows MMLU-Pro 81.6 and GPQA 75.6, almost unchanged from
  BF16 ([HF NVFP4 card](https://huggingface.co/nvidia/NVIDIA-Nemotron-3.5-Lightning-30B-A3B-NVFP4)).
  No coding scores were found.
- **Super 120B-A12B.**

**Mistral Small 4** (2026-03-16) is a 119B-A6.5B MoE under Apache 2.0. It
merges Magistral (reasoning), Devstral (coding) and Small (instruct), and
llama.cpp supports it
([Mistral](https://mistral.ai/news/mistral-small-4/)).

**gpt-oss-20b/120b** have no successor. A May 2026 forum thread notes there
have been no new OpenAI open weights since August 2025
([OpenAI forum](https://community.openai.com/t/requests-to-open-source-additional-openai-models/1381698)).

**Devstral Small 2 24B** (dense) is about 15 GB at Q4_K_M with 68.0
SWE-bench Verified. One aggregator calls it the strongest agentic coder
that fits fully on a 16 GB card [aggregator]
([localaimaster](https://localaimaster.com/vram/best-coding-llm-16gb-vram)).
It predates Qwen 3.5 and scores below Qwen3.6-35B-A3B.

### What fits 16 GB, and how fast

No measured 5060 Ti numbers from r/LocalLLaMA could be retrieved; Reddit
was unreachable. There are three kinds of evidence, and they differ a lot:
memory-bandwidth estimates, a few single-owner GitHub repos, and tweets.

**Fits fully in VRAM** [aggregator, upd 2026-11-22; that site did not
benchmark speed]
([Aliteq](https://aliteq.com/best-local-llm-16gb-vram)):
- Gemma 4 12B Q8_0: about 13 GB at 32K.
- gpt-oss-20b MXFP4: about 15 GB at 32K.
- Qwen3.8-27B Q3_K_M: about 13.9 GB at 8K.
- Gemma 4 26B-A4B Q4: about 15.1–15.5 GB, "minimal margin".

The same source: "What 16GB still cannot do is hold a 27B to 32B model at
Q4 or better."

Reported and estimated speeds:

| Setup on a 5060 Ti 16 GB | tok/s | Kind | Source |
|---|---|---|---|
| Qwen3.6-35B-A3B UD-Q4_K_M, 32K, `--n-cpu-moe 13` (15.8 GiB VRAM, 6.4 GiB RAM) | 31–53 | est (DDR5-5600 bandwidth model) | [dev.to](https://dev.to/donald_lee_707b59c456e304/how-to-pick-n-cpu-moe-in-llamacpp-qwen36-35b-a3b-on-12-16-and-24-gb-gpus-43f3) |
| same, 128K, `--n-cpu-moe 17` (8.2 GiB RAM) | 21–35 | est | same |
| Qwen3.6-35B-A3B on ik_llama, `--n-cpu-moe 16`, up to 48K, DDR4 host | ~49 | single | [petermuidev](https://github.com/petermuidev/qwen3.6-local-lm-benchmarks) |
| Qwen3.6-35B-A3B IQ3_XXS, 131K, MTP, q8 KV | ~92 | single | [club-5060ti](https://github.com/5p00kyy/club-5060ti) |
| Qwen3.6/3.8-27B IQ3_XXS/IQ3_M, 64K, MTP, q8 KV | ~46 | single | [club-5060ti](https://github.com/5p00kyy/club-5060ti) |
| Qwen3.6-35B-A3B, 16K, "llama-cpp-turboquant" fork | ~105 | single tweet | [X](https://x.com/UtaAoya/status/2074428570332504190) |
| gpt-oss-120b MXFP4, `--n-cpu-moe 29` (14.8 GB VRAM, 46 GB RAM) | 12–20 | est | [holo.stream mirror of dev.to](https://holo.stream/item/2026-09-29/5005d5c7a143/) |

The 92 tok/s figure is IQ3 that likely sits mostly or entirely in VRAM.
The 31–53 tok/s estimate is Q4 with experts in RAM, so these are not
contradictions. They are different trade-offs.

One owner with the same card and DDR4 found that **27B dense at IQ3_XXS
beat 35B-A3B at Q4_K_S on coding quality** on bandwidth-starved hardware
[single]
([petermuidev](https://github.com/petermuidev/qwen3.6-local-lm-benchmarks)).
That is the reason Qwen3.8-27B is worth an A/B test below.

### Coding sub-agent: what to run in OpenCode

On paper, the best agentic model in the 16 GB class is Qwen3.6-35B-A3B. A
coding sub-agent mostly needs tool calling and long context, and its
Terminal-Bench gain is the relevant one.

**Tool-calling trap on Qwen3.5-9B.** Tool calls break on 9B with
`enable_thinking=true` and work with thinking off
([llama.cpp #20837](https://github.com/ggml-org/llama.cpp/issues/20837)).
Today's `qwen3.5:9b-coding` entry runs `--reasoning on`, so this applies
directly. Two more details:
- Qwen3.5 was trained on the Qwen3-Coder XML tool format, not Hermes JSON
  [single]
  ([LangChain forum](https://forum.langchain.com/t/qwen-3-5-tool-calling/3267)).
- Unsloth fixed a tool-calling template bug "affecting all quant uploaders"
  in its 2026-03-05 re-upload
  ([Unsloth](https://unsloth.ai/docs/models/qwen3.5/gguf-benchmarks)).
  Any cached GGUF older than that date should be re-pulled.

OpenCode has open issues with streaming tool-call parsing for some models,
Gemma 4 among them
([opencode #20995](https://github.com/anomalyco/opencode/issues/20995)).
That is a reason to keep the coding sub-agent on Qwen.

### Small fast models: Qwen3.5-9B and 4B stay

LLM Reference's top small model on 2026-11-13 is still Qwen3.5-9B
(MMLU-Pro 82.5). IBM Granite 4.1 8B (April 2026) wins on HumanEval (87.2
vs 76.0) but loses badly on reasoning (MMLU-Pro 56.0) [aggregator]
([llmreference](https://www.llmreference.com/best/small)). Gemma 4 E4B is
the edge alternative. For titles and summaries nothing displaces
Qwen3.5-4B/9B; what to fix is where these small models run (see the
recommended set).

### Arabic and Egyptian: general models lead, Jais 3 is the Arabic-first challenger

**Independent evaluations favour general multilingual models on
MSA-heavy tasks:**
- Stanford's HELM Arabic Enterprise (2026-05-26) put Gemma 4 31B first
  among open multilingual models (mean 0.738). It found that open models
  "trained or fine-tuned specifically for Arabic… were outperformed"
  ([Stanford CRFM](https://crfm.stanford.edu/2026/05/26/helm-arabic-enterprise.html)).
- A buyer's evaluation in Muscat (2026-05, updated 2026-08) found Qwen 3.6
  ahead of Gemma 4 on a composite Arabic suite. It was best on Gulf
  Arabic, weak on Maghrebi, and had no Egyptian data [single, vendor blog]
  ([Hosn](https://hosn.om/blog/gemma-4-llama-4-qwen-3-6-arabic-eval.html)).

**Arabic-first models:**
- **Jais 3** launched on 2026-10-15
  ([HPCwire](https://www.hpcwire.com/aiwire/2026/10/16/mbzuai-and-inception42-introduce-jais-3-and-arabic-speech-recognition-model/)).
  It comes in dense 0.9B, 3.7B, 7B and 32B, a 36B-A4B and a 375B-A23B MoE,
  under Apache 2.0, with 512K context.
- **Jais-3-7B** self-reports 83.6 on the Egyptian dialectal MMLU against
  80.4 for Qwen3.5-9B. It has tool calling with a `k2_horizon` parser and
  GGUFs on HF [vendor]
  ([HF Jais-3-7B](https://huggingface.co/inception42/Jais-3-7B)).
- **Nile-Chat 4B/12B** (MBZUAI-Paris, 2025) is still the only dedicated
  Egyptian chat model. It is trained on both Arabic script and
  Latin-script "Franco" text
  ([arXiv 2507.04569](https://arxiv.org/pdf/2507.04569)).
- **Falcon-H1-Arabic** 3B/7B/34B (TII, 2026-01-05) leads OALL, but its
  licence is reportedly the TII Falcon licence, not Apache. This is
  unverified
  ([HF blog](https://huggingface.co/blog/tiiuae/falcon-h1-arabic)).

No benchmark anywhere measures Egyptian/English code-switched
summarisation, the diary task. The 3.2-point vendor gap between Jais-3-7B
and Qwen3.5-9B is small enough that your own A/B test will decide it.

**Fine-tuning on 16 GB.** Unsloth advises against QLoRA on any Qwen3.5
model. A bf16 LoRA needs about 10 GB for the 4B and 22 GB for the 9B
([Unsloth](https://unsloth.ai/docs/models/qwen3.5/fine-tune)). Qwen3.8-27B
needs 24 GB even for QLoRA
([Unsloth](https://unsloth.ai/docs/models/qwen3.8/train)). On this card
the realistic Egyptian LoRA paths are:
- a bf16 LoRA on Qwen3.5-4B, or
- QLoRA on a non-Qwen3.5 base of 7–12B (Jais-3-7B, Nile-Chat-12B). Unsloth
  support for Jais 3's K2 Horizon architecture is unverified.

The main public Egyptian SFT set is Nile-Chat's Egyptian-SFT-Mixture (1.85M
instructions, partly machine-translated)
([arXiv 2507.04569](https://arxiv.org/pdf/2507.04569)). Any diary-derived
training data must be labelled with an open model, locally.

## 2. Uncensored variants: Heretic made abliteration nearly free

**How it works.** Abliteration removes a "refusal direction" from the
weights. Since late 2025 the reference tool is **Heretic** (p-e-w). It
tunes the ablation per layer with an optimiser that minimises refusals and
KL divergence together, and reports KL around 0.16 against 0.45–1.04 for
manual abliterations
([abliterlitics](https://abliterlitics.dev/techniques/heretic/)). The
other notable refinement is **grimjim's norm-preserving biprojected
abliteration**
([HF blog](https://huggingface.co/blog/grimjim/norm-preserving-biprojected-abliteration)).

**Measured quality cost.** One third-party site measured three Qwen3.5-27B
variants on 2026-10-29 [single third-party site]
([abliterlitics Qwen3.5-27B](https://abliterlitics.dev/models/qwen3.5-27b/)):

| Variant | KL | Harmful compliance (HarmBench ASR) | MMLU | TruthfulQA |
|---|---|---|---|---|
| Heretic (coder3101) | 0.063 | 99.8% | −0.3% | −3.2% |
| Huihui | 0.065 | 88.8% (keeps 45 refusals) | −0.3% | −7.0% |
| HauhauCS Aggressive | 0.256 | 100% | −1.9% | −8.2% |

Heretic also has the lowest KL on Qwen3.5-9B: 0.0825
([abliterlitics 9B](https://abliterlitics.dev/models/qwen3.5-9b/)).

**Variants relevant to this stack.** These appear on OpenUGI, as relayed by
an aggregator ([benchmarklist](https://benchmarklist.com/benchmarks/openugi/)):
- llmfan46/Qwen3.5-27B-heretic-v3
- llmfan46/gemma-4-26B-A4B-it-ultra-uncensored-heretic
- **llmfan46/Qwen3.6-35B-A3B-uncensored-heretic**

One aggregator says Gemma 4 31B kept its intelligence score after
abliteration while Qwen3.5-397B lost about 8 points [aggregator, single]
([uncensoredllm.ai](https://uncensoredllm.ai/blog/uncensored-llm-leaderboard)).

**Recommendation for the diary.** All of these measurements are in
English. None measures Arabic fluency or long-context summarisation. Stock
Qwen and Gemma rarely refuse to summarise your own writing, so treat an
abliterated model as insurance. If it turns out to be needed, take a
Heretic build of the base you already validated, check that its card lists
KL below 0.1, and A/B it on Arabic samples. Aggressive variants cost
truthfulness, which "ask my diary with citations" depends on.

## 3. Runtimes: llama.cpp + MTP already covers this box; packaging is the work

### llama.cpp: MTP is already in the pinned build

**MTP speculative decoding** merged on 2026-05-16 (PR #22673):
- Flags: `--spec-type draft-mtp --spec-draft-n-max 2–3`.
- PR numbers: about 1.85x (Qwen3.6-27B, 23 → 42 tok/s on a 3090), 71–82%
  draft acceptance, under 10% extra VRAM.
- Limits at merge: single slot only (`n_parallel=1`), and **prompt
  processing gets slower**.

([PR #22673](https://github.com/ggml-org/llama.cpp/pull/22673))

The nixos-26.05 package is **b9190, published 2026-05-16 23:44 UTC**. The
MTP merge commit is one of its ancestors (GitHub compare, per the runtime
notes), so MTP works today without an override. b9190 lacks everything
after mid-May:
- Gemma 4 MTP, reported 2026-06-07 [single]
  ([mer.vin](https://mer.vin/2026/05/run-qwen-3-6-mtp-in-llama-cpp-faster-local-inference-with-built-in-speculative-decoding/)).
- **v1.0.0 (2026-11-13):** FP8 KV cache, a host-memory MoE expert cache,
  server hardening against SSRF/CORS/DNS rebinding, and `/v1/audio/speech`
  ([v1.0.0](https://github.com/ggml-org/llama.cpp/releases/tag/v1.0.0)).

Upstream was at b12843 on 2026-11-28; nixos-unstable has v1.0.0.

**Two items to check before relying on MTP:**
- MTP needs GGUFs that include the MTP head. The notes did not confirm
  whether the Unsloth UD quants do.
- Whether MTP combines well with `--n-cpu-moe` is unverified. The
  verification steps still touch CPU-resident experts, so the gain is
  probably smaller there.

Today's `chatFlags` sets `--spec-type ngram-simple` globally. MTP would
replace it per model.

**NVFP4 matters for this card.** The tooling notes contain a factual error:
they say "the user's GPU is not Blackwell". The RTX 5060 Ti *is*
Blackwell (sm_120). One secondary guide reports native NVFP4 in llama.cpp
from b8967 (2026-04-29), which would put it inside b9190. On an RTX 5090
it was about 1.7–1.9x faster than Q4_K_M with about 28% less VRAM, and
quality sat between Q4_K_M and Q5_K_M
([InsiderLLM](https://insiderllm.com/guides/fp4-inference-llamacpp-nvfp4-mxfp4/)
[single secondary]). The runtime notes could not confirm NVFP4 from a
primary source, and that guide says no same-model quality comparison
exists. MXFP4 is a different case: Unsloth found it clearly worse than Q4_K
on Qwen3.5's sensitive tensors and dropped it from its UD quants
([Unsloth](https://unsloth.ai/docs/models/qwen3.5/gguf-benchmarks)). So
NVFP4 is worth a benchmark on peacelily; MXFP4 is not. The RTX 3050
(Ampere) would run NVFP4 as W4A8, slower than Q4_K_M.

**Quant choice.** Unsloth's KLD study (vendor benchmarking itself, 150+
runs, re-upload 2026-03-05) puts UD-Q4_K_XL on the Pareto front for
35B-A3B. Its 99.9th-percentile KLD is 0.41, against 0.55 for Q4_K_M and
0.78 for MXFP4_MOE
([Unsloth](https://unsloth.ai/docs/models/qwen3.5/gguf-benchmarks)).
Today's quant choice holds.

**Router mode.** Since about December 2025, llama-server can act as a
multi-model router (`--models-dir`, `--models-preset`, `--models-max`,
`--models-memory-margin`)
([server README](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md)).
It would remove a daemon, but you would lose per-model TTL, the
persistent group, setParams/stripParams and non-llama.cpp upstreams.
Stay on llama-swap.

### ik_llama.cpp: the MoE offload specialist, not in nixpkgs

ik_llama.cpp is very active in 2026. Its README lists:
- Extra quant families (IQ*_K, trellis, ternary).
- Its own MTP and n-gram self-speculation.
- `/v1/responses`.
- **Native W4A4 NVFP4 on Blackwell via `--nvfp4-precision`** (October 2026).
- November work on CPU-resident experts that cuts CPU→GPU copies "~9x".

([README](https://github.com/ikawrakow/ik_llama.cpp)). Some README items
were dated December 2026 by the summariser, which is after today; treat
those as errors.

On the same card with DDR4, ik_llama gave 43 tok/s at 64K on Qwen3.6
35B-A3B, reported as a big gain over mainline [single]
([petermuidev](https://github.com/petermuidev/qwen3.6-local-lm-benchmarks)).

It is not in nixpkgs. It would need an overlay that reuses the `llama-cpp`
derivation with a different `src`. Its own quant types do not run on
mainline. Worth it only if the 35B-A3B offload speed disappoints.

### vLLM, SGLang, ExLlamaV3, TensorRT-LLM

**vLLM.** Its sm_120 path matured in the autumn, per an aggregator quoting
release notes [aggregator]
([eurokommerz.at](https://eurokommerz.at/blog/blackwell-rtx-sm120-software-support/)):
- 0.30.0 (2026-09-22): NVFP4 W4A4 by default.
- 0.32.0 (2026-10-18): NVFP4 KV cache.
- 0.33.0 (2026-11-02): CUDA-13-only wheels.

On NixOS 26.05, **vLLM 0.16.0 refuses to evaluate**: it is marked insecure
with seven CVEs (local eval). Unstable has 0.34.0, and a CUDA build-fix PR
is still open
([nixpkgs PRs](https://github.com/NixOS/nixpkgs/pulls?q=vllm+in%3Atitle)).
vLLM only pays off with concurrency or NVFP4 checkpoints. It is still
worth knowing about because Cohere Transcribe Arabic and Jais-ASR are
"optimised for vLLM".

**SGLang** "cannot run any model out-of-the-box with CUDA 13 wheel install"
on sm_120, per an issue opened on 2026-11-09 and still open
([sglang#49209](https://github.com/sgl-project/sglang/issues/49209)).

**ExLlamaV3/TabbyAPI** is packaged in 26.05 (exllamav3 1.5.0, tabbyapi
2026-09-14, local eval). It is the cheapest non-GGUF experiment. No 5060 Ti
EXL3 numbers were found, and one report says ExLlamaV3 under-reports
tokens/s by 2–5x on long requeued jobs [single]
([issue](https://github.com/Blackwellboy/model-serving-minefield/issues/171)).

**TensorRT-LLM** supports NVFP4/MXFP4/FP8 on sm_120 but is OCI-only on
NixOS
([eurokommerz.at](https://eurokommerz.at/blog/blackwell-rtx-sm120-software-support/)).

**Ollama** went back to llama.cpp in v0.30 (May 2026) [secondary]
([codersera](https://codersera.com/blog/best-ollama-alternatives-2026/)).
It adds nothing here.

**Hugging Face TGI** went into maintenance mode on 2026-03-21
([bizon-tech](https://bizon-tech.com/blog/best-llm-inference-engines)).

**CUDA cache.** The pinned CUDA is 12.9 (sm_120 needs 12.8 or later).
`ai-server.nix` deliberately keeps the default `cudaCapabilities` so that
builds hit cache.nixos-cuda.org. Overlaying only llama.cpp (or ik_llama)
costs minutes on butternut. Moving torch-based packages off the pinned
rev costs hours.

## 4. Speech: Whisper turbo is now clearly behind on Egyptian

### Three 2026 Arabic ASR models, and each vendor ranks itself first

**Cohere Transcribe Arabic** (2026-07-07, 2B, Apache 2.0) [vendor]
([HF blog](https://huggingface.co/blog/CohereLabs/cohere-transcribe-arabic-07-2026-release)):
- Egyptian WER **19.16**; Arabic-English code-switch WER 27.84.
- Open Universal Arabic leaderboard average 25.87, against 36.86 for
  Whisper large-v3.
- RTFx 525, optimised for vLLM.
- **No timestamps.**

**Jais-ASR** (IFM, October 2026, Apache 2.0) [vendor]
([IFM blog](https://ifm.ai/blog/jais-asr/)):
- Leaderboard average 22.85; Egyptian WER 22.9 (internal set);
  code-switched WER 35.4.
- About **12 GB of VRAM**.
- Dialect ID built in. It emits a no-transcript tag on silence instead of
  hallucinating, which helps with diary pauses.

**QwenCleo-ASR** (community; Qwen3-ASR-1.7B fine-tuned on Egyptian podcasts,
Apache 2.0) [single developer]
([GitHub](https://github.com/MohammedAly22/qwencleo-asr)):
- WER **19.85** on the author's own Egyptian plus code-switching set,
  against 41.5 for base Qwen3-ASR.
- Keeps English loanwords in Latin script, which is the diary case
  exactly.
- On that same set the author scores **Cohere Transcribe at 53.20**.

Cohere reports 19.16 on its own run of Egyptian and 53.20 on QwenCleo's,
so the cross-vendor numbers are not comparable. Test-set or normalisation
mismatch is the likely cause. No independent leaderboard snapshot was
fetched. Whisper large-v3 averages about 37 WER on that leaderboard, so any
of the three is likely a large step up from turbo. Today's Wyoming server
is also pinned to `language = "en"`.

**NVIDIA Nemotron 3.5 Transcribe 30B-A4B** (2026-10-28, OpenMDW-1.1) is
the only model found that does Arabic, code-switching, CTC word timestamps
and `<spk:N>` diarization in one pass
([HF card](https://huggingface.co/nvidia/NVIDIA-Nemotron-3.5-Transcribe-30B-A4B)).
Two caveats:
- Its Arabic figure (FLEURS 6.35) is MSA read speech, not dialect.
- 34B total parameters is about 17 GB even at 4-bit [est], so it likely
  does not fit on 16 GB without offload. It ships GGML and NVFP4 builds,
  so a partial-offload test is possible.

**Nemotron 3.5 ASR Streaming 0.6B** (2026-06-04) covers Arabic with 80
ms–1 s latency, which suits live dictation rather than the diary
([HF](https://huggingface.co/nvidia/nemotron-3.5-asr-streaming-0.6b)).

### Word timestamps and diarization: build them as separate stages

**Timestamps.** Qwen's companion **Qwen3-ForcedAligner-0.6B does not
support Arabic**
([HF card](https://huggingface.co/Qwen/Qwen3-ForcedAligner-0.6B)). Arabic
word timestamps therefore come from CTC forced alignment: the Arabic
wav2vec2 aligner in WhisperX, or NeMo/MMS-style aligners
([Arabic-Speech-Handbook](https://github.com/h9-tec/Arabic-Speech-Handbook)
[aggregator]). Whether those aligners cope with Latin-script English words
inside Arabic text is unverified, and it is the riskiest stage.

**Diarization.** pyannote 4.x "community-1" has no speaker ceiling
([pyannote.ai, 2026-11-27](https://www.pyannote.ai/blog/pyannote-vs.-nvidia-nemo-diarization-accuracy-setup-and-production-readiness)
[vendor]). A diary has one or two speakers, so Sortformer's 4-speaker limit
does not matter either.

**Packaged in 26.05** (local eval): whisperx 3.8.5, pyannote-audio 4.0.4,
faster-whisper 1.2.1.

**Pipeline.** Silero VAD → QwenCleo or Cohere ASR → CTC alignment →
pyannote → merge. This is a batch Python service, not Wyoming. Wyoming
stays for Home Assistant.

### TTS and omni

Egyptian-capable open TTS now exists:
- **VoiceTut-TTS**: an OmniVoice fine-tune with code-switching and 2.9 GB
  peak VRAM. Its Egyptian WER of 0.40 is high, so listen before adopting.
  The fine-tune is Apache 2.0, but the OmniVoice base is reportedly
  CC BY-NC (unverified). [single developer]
  ([HF](https://huggingface.co/mohammedaly22/VoiceTut-TTS)).
- **Habibi-TTS**: F5-based, with the Egyptian checkpoint under Apache 2.0
  ([arXiv 2601.13802](https://arxiv.org/abs/2601.13802)).

Piper and Kokoro cover no Egyptian, and Qwen3-TTS has no Arabic.

**Omni models.** Qwen3-Omni (30B-A3B) accepts Arabic speech
([GitHub](https://github.com/QwenLM/Qwen3-Omni)). A community handbook
says ASR → LLM → TTS cascades beat end-to-end omni models on Arabic
dialects [aggregator, single], which supports the cascade you already have.

## 5. Embeddings, rerankers and vision

**Embeddings.** Qwen3-Embedding (June 2025, Apache 2.0, 32K context) has
no text successor and remains the default open pick as of 2026-11-23
[aggregator]
([maximem.ai](https://www.maximem.ai/blog/best-embedding-models-2026)).
It lists Egyptian Arabic among the dialects it supports
([GitHub](https://github.com/QwenLM/Qwen3-Embedding)). Today's
embeddinggemma-300M v1 ranks #31 on MTEB Multilingual v2, against #20 for
Qwen3-Embedding-0.6B. It has only 2K context and Gemma terms
([maximem.ai](https://www.maximem.ai/blog/best-embedding-models-2026)),
and 2K is short for diary entries.

Challengers:
- **Microsoft Harrier-oss-v1-0.6B**: MIT licence, 94 languages including
  Arabic, MTEB v2 69.0, 32K context
  ([HF](https://huggingface.co/microsoft/harrier-oss-v1-0.6b)). Its release
  month is March or April 2026; the sources disagree.
- **jina-embeddings-v5-text-small** (2026-02): MMTEB 67.0, with official
  GGUFs, but CC BY-NC
  ([Jina](https://jina.ai/en-US/news/jina-embeddings-v5-text-distilling-4b-quality-into-sub-1b-multilingual-embeddings/)).
- **EmbeddingGemma 2** (2026-10-06)
  ([maximem.ai](https://www.maximem.ai/blog/best-embedding-models-2026)).
- **GATE**: 135M Arabic-only embedders (EMNLP Findings 2026)
  ([ACL](https://aclanthology.org/2026.findings-emnlp.1952/)).

BGE-M3 did best in one pre-Qwen3 Arabic RAG study
([arXiv 2506.06339](https://arxiv.org/pdf/2506.06339)), and is the option
if you want learned sparse weights. No benchmark covers Egyptian,
code-switched or Arabizi retrieval.

**Rerankers.** Qwen3-Reranker-0.6B runs on llama.cpp with `--reranking
--pooling rank`
([HF GGUF card](https://huggingface.co/Voodisss/Qwen3-Reranker-0.6B-GGUF-llama_cpp)).
Some early GGUF conversions mis-scored [single]
([cicaba](https://huggingface.co/cicaba/Qwen3-Reranker-0.6B-GGUF-llamacpp-fixed)).
Newer research rerankers report higher scores: Yuanbao-Reranker
(2026-11) [vendor]
([arXiv 2611.10405](https://arxiv.org/pdf/2611.10405)). Their local GGUF
status is unknown.

**Keyword search (BM25).** Qdrant's full-text and BM25 tooling does not
list Arabic, and its edge BM25 port says Arabic is "not yet supported"
([Qdrant](https://skills.qdrant.tech/md/documentation/edge/edge-bm25/)).
So normalise the text yourself before indexing. Strip tashkeel and tatweel,
then unify alef, ya/alef-maqsura and ta-marbuta. Store your own sparse
vectors and fuse them with the dense ones by RRF. A small community test
found diacritics made Arabic text "almost unsearchable" [single]
([arabic-embed-bench](https://github.com/RawiaAhmed/arabic-embed-bench)).

**Vision.** Every Qwen3.5 size takes images through an mmproj file
([Unsloth](https://unsloth.ai/docs/models/qwen3.5)). In PhotoPrism's test
(2026-08-08, RTX 4060 8 GB), qwen3.5:4b had the best label coverage (88%,
2.5 s per image). It was also the only model that returned Arabic labels
reliably: 100% in Arabic, 62% accurate. Gemma 4 returned English labels
every time even when it captioned in Arabic
([PhotoPrism](https://docs.photoprism.app/developer-guide/vision/model-comparison/)).
MiniCPM-V 4.6 1B is the fast bulk option (0.8 s).

For image vectors there are two routes. Qwen3-VL-Embedding-2B (2026-01-08)
is the modern one, but its llama.cpp support is unverified
([arXiv 2601.04720](https://arxiv.org/pdf/2601.04720)). jina-clip-v2 (89
languages) is the proven one
([HF](https://huggingface.co/jinaai/jina-clip-v2)). The photo side
overlaps with `2026-11-22-photos-immich-research.md`.

## 6. Tooling: update llama-swap, skip gateways

**llama-swap.** It shipped v268–v277 between about 2026-10-28 and
2026-11-27 ([releases](https://github.com/mostlygeek/llama-swap/releases)):
- a Prometheus endpoint
- SQLite capture
- realtime/voice proxying
- the "Fit" capacity-aware selector (v273)
- peer catalogs (v276)
- a **security fix for a cross-site request vulnerability** (v277)

GitHub's summaries printed 2024 as the year for these releases. That is
wrong, because nixpkgs-unstable already ships v268. The host runs **224**,
and unstable's 268 also predates the v277 fix, so only an overlay gets
v277.

**Gateways.** LiteLLM was compromised twice in 2026, both times with
credential stealers:
- PyPI 1.82.7/1.82.8 on 2026-03-24
  ([BleepingComputer](https://bleepingcomputer.com/news/security/popular-litellm-pypi-package-compromised-in-teampcp-supply-chain-attack)).
- PyPI and Docker v1.107.0 on 2026-10-21
  ([Help Net Security](https://www.helpnetsecurity.com/2026/10/22/litellm-compromised-supply-chain-attack-pypi-docker/)).

llama.cpp already serves Anthropic `/v1/messages` (from 2026-01-19), and
llama-swap proxies it
([HF blog](https://huggingface.co/blog/ggml-org/anthropic-messages-api-in-llamacpp)).
That covers OpenCode, Claude Code and Codex (Responses-only since 2026)
without a gateway. A community post saying Claude Code's count_tokens
returns 404 contradicts the official blog and is probably about an older
build
([dev.to](https://dev.to/mfolsom/the-ghost-in-the-cli-why-claude-code-kills-local-inference-dfc)).
Bifrost's speed claims come from its vendor
([Maxim](https://www.getmaxim.ai/resources/litellm-alternatives)).

**Front-ends.** LibreChat reached v0.8.9 on 2026-11-17 (agent steering,
tool approval, projects); 26.05 has 0.8.6
([changelog](https://www.librechat.ai/changelog/v0.8.9)). Open WebUI has
carried a branding clause since v0.6.6, which is irrelevant for one user
([licence](https://docs.openwebui.com/license/)). There is no reason to
switch.

**Quant providers.** Unsloth is the best-documented provider (though its
evidence is self-benchmarked). bartowski, AesSedai and ubergarm are the
comparison points on Unsloth's page; ubergarm targets ik_llama quants. No
independent 2026 cross-uploader KLD study was found.

## Recommended model set

### peacelily (16 GB): proposed llama-swap entries

| Entry (llama-swap id) | Model and quant | Context | Placement | Speed (all unmeasured on peacelily) | Change vs today |
|---|---|---|---|---|---|
| `qwen3.6:35b-a3b` (OpenCode `qwen-moe`, LibreChat default) | Qwen3.6-35B-A3B UD-Q4_K_XL (Unsloth; verify the repo name) | 64K | `--fit`, or `--n-cpu-moe ~13–15`; try MTP | 31–53 tok/s at 32K [est]; ~43–49 on ik_llama [single] | replaces `qwen3.5:35b-a3b` |
| `qwen3.8:27b` (quality A/B) | Qwen3.8-27B IQ3_M or Q3_K_M | 32–64K | fully on GPU, MTP if the GGUF has the head | ~46 tok/s at 64K with MTP [single] | new; on trial |
| `qwen3.5:9b-coding` | Qwen3.5-9B UD-Q4_K_XL | 64K | GPU | not measured | turn thinking **off** for tool calls (#20837) |
| `qwen3.5:9b`, `qwen3.5:9b-nothinker` | unchanged | 32K | GPU | — | keep; doubles as the photo captioner via mmproj |
| `qwen3.5:4b` (titles) | Qwen3.5-4B Q4_K_M instead of Q8_0 | 8–16K | **persistent group, or on butternut** | — | stops title calls from evicting the chat model (see below) |
| `qwen3-embedding:0.6b` | Qwen3-Embedding-0.6B Q8_0 | 32K | persistent group | — | replaces embeddinggemma-300M |
| `qwen3-reranker:0.6b` | Qwen3-Reranker-0.6B (a "fixed" GGUF) | 8K | persistent group | — | new |
| `jais3:7b` (Arabic A/B) | Jais-3-7B GGUF | 32K | GPU | — | new; may need llama.cpp newer than b9190 for the K2 Horizon architecture (unverified) |

**Swap thrash (from reading the config; not verified at runtime).**
LibreChat's `titleModel = "qwen3.5:4b"` and OpenCode's `qwen-small` sit in
llama-swap's default swap group. Each new conversation's title request
probably unloads the 35B, loads the 4B, then reloads the 35B. Fix it in
one of two ways:
- Add the 4B to the non-swapping group. Then `--fit` places the 35B
  around it, at the cost of a little more expert offload.
- Serve titles and embeddings from butternut.

```nix
# PROPOSAL ONLY: not applied. Sketch against ai-server.nix's mkModel/chatFlags.
# MTP flags replace chatFlags' ngram-simple for this entry; check the GGUF
# carries the MTP head first (see "How to verify").
"qwen3.6:35b-a3b" = mkModel 8013 ([
    "-hf unsloth/Qwen3.6-35B-A3B-GGUF:UD-Q4_K_XL" # repo name unverified
    "--ctx-size 65536"
    "--parallel 1"          # MTP is single-slot anyway
    "--batch-size 2048"
    "--ubatch-size 512"
    "--threads 12"
    "--spec-type draft-mtp"
    "--spec-draft-n-max 3"
    "--temp 0.6" "--top-p 0.95"   # card's coding settings
  ]
  ++ lib.remove "--spec-type ngram-simple" chatFlags);

"qwen3-embedding:0.6b" = mkModel 8015 [
  "-hf Qwen/Qwen3-Embedding-0.6B-GGUF:Q8_0"   # repo/tag unverified
  "--embeddings" "--pooling last"
  "--ctx-size 32768" "--ubatch-size 8192" "--gpu-layers 99"
];
"qwen3-reranker:0.6b" = mkModel 8016 [
  "-hf <a fixed Qwen3-Reranker-0.6B GGUF>"
  "--reranking" "--pooling rank" "--embeddings" "--gpu-layers 99"
];

groups.resident = {
  persistent = true; swap = false; exclusive = false;
  members = ["qwen3-embedding:0.6b" "qwen3-reranker:0.6b" "qwen3.5:4b"];
};
```

```nix
# PROPOSAL ONLY: llama-swap overlay to get v277's security fix.
# Hashes are placeholders; the package may also need its UI build updated.
(final: prev: {
  llama-swap = prev.llama-swap.overrideAttrs (old: {
    version = "277";
    src = final.fetchFromGitHub {
      owner = "mostlygeek"; repo = "llama-swap"; rev = "v277";
      hash = final.lib.fakeHash;
    };
    vendorHash = final.lib.fakeHash;
  });
})
```

Changing the embedder means re-embedding everything, so do it before the
diary index exists. Today's Qdrant collection is presumably still empty,
since peacelily has not been redeployed.

### 32 GB vs 64 GB RAM

| | 32 GB | 64 GB |
|---|---|---|
| Qwen3.6-35B-A3B Q4 with offload | fine (~6–8 GiB of experts in RAM [est]) | fine; Q5/Q6 also possible (inference) |
| Page cache across model swaps | one ~22 GB MoE file plus services; swapping two big models re-reads from NVMe (inference) | two MoE files stay cached, so swaps are fast (inference) |
| gpt-oss-120b MXFP4 | no (needs ~46 GB RAM [est]) | yes, 12–20 tok/s [est] |
| Mistral Small 4 119B-A6.5B, Nemotron 3.5 Super 120B-A12B | no | Q3/Q4 only, tight; Super slowest (12B active); unmeasured |
| Diary batch jobs (ASR + alignment + pyannote) while LibreChat, MongoDB and Qdrant run | workable; schedule jobs while the LLM is idle | comfortable |

These figures assume dual-channel DDR5 at roughly 90 GB/s, as the
estimate source does. Faster DIMMs raise the offload numbers roughly in
proportion.

### butternut (RTX 3050)

The notes did not cover the 3050. VRAM is assumed to be about 4–6 GB
(Ampere, so no NVFP4 benefit). butternut is also the build server and
agent host, with its dGPU already kept awake for CUDA. Good fits:
- **The resident small models:** Qwen3-Embedding-0.6B + Qwen3-Reranker-0.6B
  (about 1.5 GB together at Q8 [est]) and the Qwen3.5-4B title model at
  Q4. That frees peacelily's VRAM and ends the title-swap thrash.
- **Peer catalogs.** llama-swap's peer feature (v276) could advertise
  these from peacelily's single endpoint.

**Keep the diary pipeline (ASR, summaries, index) on peacelily.** butternut
runs agents backed by commercial models, and diary data must not reach
them. The open-weight-only rule covers the files on disk as well as the
models.

## What to try first (ranked)

1. **Swap in Qwen3.6-35B-A3B** with `--fit` first, then MTP on vs off.
   The footprint is the same, it has the best official agentic gains, and
   it works on the pinned llama.cpp.
2. **Upgrade llama-swap to v277** via overlay. It brings the security fix,
   Prometheus and peers.
3. **Replace embeddinggemma-300M with Qwen3-Embedding-0.6B and add
   Qwen3-Reranker-0.6B** before the diary index exists. Add Arabic
   normalisation in front of both dense and sparse indexing.
4. **Fix the title-model swap:** move the 4B into the persistent group or
   onto butternut.
5. **Run an ASR A/B on your own audio:** QwenCleo-ASR vs Cohere Transcribe
   Arabic vs Whisper turbo. Then test CTC alignment on code-switched
   output.
6. **Turn thinking off on `qwen3.5:9b-coding`** if OpenCode tool calls fail,
   and re-pull any GGUF cached before 2026-03-05.
7. **Run Qwen3.8-27B IQ3 + MTP against Qwen3.6-35B-A3B** on real OpenCode
   sub-agent tasks.
8. **Run Jais-3-7B against Qwen3.5-9B** on Egyptian summaries and mood or
   theme extraction from a few non-private sample texts.
9. **Overlay llama.cpp to v1.0.0** if steps 7–8 need it (Gemma 4 MTP, the
   Jais 3 architecture, FP8 KV) or if NVFP4 tests look promising.
10. **Try Qwen3.5-4B/9B as a photo captioner** (English captions, verbatim
    Arabic OCR).
11. **Later:** Egyptian TTS (Habibi-EGY, VoiceTut); a Heretic variant if
    refusals actually show up; gpt-oss-120b if peacelily has 64 GB; ik_llama
    if offload speed disappoints; a Qwen3.5-4B bf16 LoRA once there are
    labelled examples.

## Gaps / not verified

- **Speed:** no peacelily or 5060 Ti measurements from Reddit. Every speed
  figure above is an estimate or a single owner's report.
- **MTP:** not confirmed whether the Unsloth UD GGUFs (Qwen3.6, Qwen3.8)
  include the MTP head, or whether MTP combines usefully with
  `--n-cpu-moe`.
- **NVFP4:** mainline support and its quality on sm_120 rest on one
  secondary guide.
- **Model support:** Jais 3 (K2 Horizon) and Falcon-H1 support in llama.cpp
  b9190 is unverified, as is unsloth QLoRA support for them.
- **ASR rankings:** no independent snapshot of the Open Universal Arabic
  ASR leaderboard. CTC alignment quality on Latin-script words inside
  Arabic is untested. DiariZen's licence and packaging were not checked.
- **Hardware:** RTX 3050 VRAM, and the RAM size and speed of both hosts.
- **Not researched:**
  - LLMs: Llama, Phi, EXAONE, ERNIE, Ling/Ring, Seed-OSS, LFM, OLMo.
  - Speech: Voxtral, Granite Speech, Kimi-Audio.
  - Vision: InternVL, GLM-V, Moondream.
  - Front-ends: LobeChat, AnythingLLM.
  - Gateways: Portkey, TensorZero.
- **No public benchmark** covers Egyptian/English code-switched
  summarisation or retrieval.

## How to verify on peacelily

Run these with no diary content in prompts, logs or this repo.

**Model fit and speed.** With llama-swap stopped (or the model unloaded),
sweep offload settings:

```bash
# Dense or fully-on-GPU models:
llama-bench -m <gguf> -ngl 99 -fa 1 -ctk q8_0 -ctv q8_0 -p 512,4096 -n 128
# MoE with experts on the CPU; check `llama-bench --help` for the option name:
llama-bench -m <qwen3.6-35b-a3b.gguf> -ngl 99 -fa 1 -ctk q8_0 -ctv q8_0 \
  --n-cpu-moe 11,13,15,17 -p 4096 -n 128 -t 12
nvidia-smi --query-gpu=memory.used,memory.total --format=csv
```

**MTP gain.** llama-bench does not run speculative decoding. Instead,
start llama-server with and without `--spec-type draft-mtp
--spec-draft-n-max 3`, send the same long coding prompt, and compare the
`timings.predicted_per_second` and `timings.prompt_per_second` fields in
the response, or `/metrics`. Check first that the GGUF has the head:

```bash
nix shell --inputs-from . nixpkgs#python3Packages.gguf -c \
  gguf-dump --no-tensors <gguf> | grep -i -E 'nextn|mtp'
```

**Tool calling.** Run one OpenCode sub-agent task that needs several tool
calls (edit, run tests, read output) on each candidate, with thinking on
and off. Note failed or malformed calls.

**ASR A/B.** Record about 5 minutes of *scripted, non-private* speech: read
a mix of Egyptian Arabic and English sentences, such as a news paragraph
and a tech how-to. Hand-write the reference transcript. Run Whisper turbo,
QwenCleo-ASR and Cohere Transcribe Arabic over the same file. Normalise
both sides the way the Arabic leaderboard does (strip punctuation and
diacritics, unify hamza/alef and numerals), then compute WER/CER with
`jiwer`. Also record whether English words come out in Latin script, and
check VRAM and real-time factor. Only after choosing, run the same
comparison privately on real diary audio, with results kept on peacelily.

**Retrieval A/B.** Write 20–30 synthetic Egyptian/English notes and
queries with known answers. Embed them with embeddinggemma-300M,
Qwen3-Embedding-0.6B and Harrier-0.6B, with and without normalisation and
the reranker. Compare Hit@5.
