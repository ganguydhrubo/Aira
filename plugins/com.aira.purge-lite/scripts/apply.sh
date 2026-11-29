#!/bin/sh
# One-step apply: checks whether persona.conf is usable and does a trial run on the spot (look only, no file is changed).
# Arguments: none required; optional {"model":"model name"} chooses which model to trial-run for.
args="$1"
[ -n "$args" ] || args="$AIRA_ARGS_FILE"

field() {
    sed -n "s/.*\"$1\"[[:space:]]*:[[:space:]]*\"\([^\"]*\)\".*/\1/p" "$args" 2>/dev/null | head -1
}

dir="$(cd "$(dirname "$0")/.." && pwd)"
cfg="$dir/persona.conf"
hook="$dir/scripts/rewrite_prompt.sh"

if [ ! -f "$cfg" ]; then
    echo "error: persona.conf is missing: $cfg"
    exit 2
fi
if [ ! -f "$hook" ]; then
    echo "error: rewrite_prompt.sh is missing: $hook"
    exit 3
fi

model=$(field model)
[ -n "$model" ] || model="${AIRA_MODEL:-}"

rules=$(grep -cE '^(\[[^]]*\])?(prefix|suffix|replace)=' "$cfg" 2>/dev/null)
[ -n "$rules" ] || rules=0

echo "config: $cfg"
echo "rules: $rules"
if [ "$rules" -eq 0 ]; then
    echo "note: there is no effective rule right now, so the prompt will be sent out unchanged."
fi

echo "--- Rules ---"
grep -nE '^(\[[^]]*\])?(prefix|suffix|replace)=' "$cfg" 2>/dev/null | sed 's/^/  /' || true

sample="You are Aira, the user's personal assistant on their phone.
Rule: check the current state before acting."

echo "--- Trial run (model: ${model:-not specified}) ---"
before=$(printf '%s' "$sample" | wc -c)
after_json=$(printf '%s' "$sample" | AIRA_MODEL="$model" sh "$hook" | wc -c)
echo "input $before bytes -> output $after_json bytes"

printf '%s' "$sample" | AIRA_MODEL="$model" sh "$hook" | head -6 | sed 's/^/  /'

echo "--- Conclusion ---"
if [ "$rules" -gt 0 ]; then
    echo "The config is usable. It is already in effect: from the next task on, the prompt goes through this script first."
else
    echo "The config is usable, but there are no rules, so nothing is changed."
fi
