#!/bin/sh
# One-step restore: puts persona.conf back to the default (all comments, so the prompt is not modified).
# The original content is backed up to .runtime/backups/ first and can be taken back at any time.
args="$1"
[ -n "$args" ] || args="$AIRA_ARGS_FILE"

dir="$(cd "$(dirname "$0")/.." && pwd)"
cfg="$dir/persona.conf"
backupdir="$dir/.runtime/backups"
mkdir -p "$backupdir" || { echo "error: cannot create $backupdir"; exit 2; }

if [ -f "$cfg" ]; then
    stamp=$(date +%Y%m%d-%H%M%S)
    bak="$backupdir/persona.conf.$stamp.bak"
    cp "$cfg" "$bak" || { echo "error: backup failed, nothing changed"; exit 3; }
    echo "backup: $bak"
fi

cat > "$cfg" <<'EOS'
# Prompt rewrite config. Takes effect from the next task.
# Wrap the whole prompt: prefix= (placed first) suffix= (placed last)
# Replace one by one: replace=old text=>new text (literal match, not a regex)
# Put [model name fragment] at the start of a line to apply only to that model, for example [claude]prefix=...
#
# Example: conclusion first
# prefix=Give the conclusion first, then the reasons. If you are unsure, say so directly and do not go around it.
#
# Example: shorten the identity sentence (the left side is Aira's original text, the right side is what to change it to)
# replace=You are Aira, the user's personal assistant on their phone.=>You are Aira.
#
# Example: add a requirement for one model only
# [gpt]suffix=Keep answers within three sentences.
EOS
echo "restored: $cfg"
echo "rules now: $(grep -cE '^(\[[^]]*\])?(prefix|suffix|replace)=' "$cfg" 2>/dev/null || echo 0)"
