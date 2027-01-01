#!/usr/bin/env bash
# Decode speed of the llama-swap chat models on peacelily, one after another,
# with the same fixed prompts (no personal data): tok/s, draft acceptance and
# VRAM after load. Run on peacelily after a deploy:
#   bash scripts/peacelily-draft-ab.sh [model ...]
# Default models: the Qwen3.6 35B plain vs DFlash2, and Inkling-2-Mini.
# The first load of a model downloads it (the drafter: ~0.55 GB).
set -euo pipefail

url=${LLAMA_SWAP_URL:-http://127.0.0.1:9292}
models=("$@")
[ ${#models[@]} -gt 0 ] || models=("qwen3.6:35b-a3b" "qwen3.6:35b-a3b-dflash2" "inkling-2-mini")

prompts=(
  "Write a Python function that parses an ISO 8601 duration like P3DT4H5M into seconds, with tests."
  "Explain, step by step, how a NixOS module's option merging resolves two definitions of a list option."
  "Refactor this shell loop into a function with error handling: for f in *.log; do gzip \"\$f\"; done"
)

for m in "${models[@]}"; do
  echo "== $m"
  start=$(date +%s)
  # Load (swaps out the previous chat model); the residents stay.
  curl -sf "$url/v1/chat/completions" -H 'content-type: application/json' \
    -d "$(jq -n --arg m "$m" '{model:$m, messages:[{role:"user",content:"hi"}], max_tokens:1}')" >/dev/null
  echo "   loaded in $(($(date +%s) - start)) s; VRAM used: $(nvidia-smi --query-gpu=memory.used --format=csv,noheader)"
  for p in "${prompts[@]}"; do
    curl -sf "$url/v1/chat/completions" -H 'content-type: application/json' \
      -d "$(jq -n --arg m "$m" --arg p "$p" '{model:$m, messages:[{role:"user",content:$p}], max_tokens:512, temperature:0, reasoning_effort:"low"}')" |
      jq -r '.timings | "   \(.predicted_n) tok at \(.predicted_per_second|floor) tok/s, prefill \(.prompt_per_second|floor) tok/s" + (if .draft_n then ", draft accepted \(.draft_n_accepted)/\(.draft_n)" else "" end)'
  done
done

echo "== RAM after the runs (a spilled model shows as a large llama-server RSS)"
ps -C llama-server -o rss=,args= | awk '{printf "   %5.1f GB  %s\n", $1/1048576, $0}' | cut -c1-140
