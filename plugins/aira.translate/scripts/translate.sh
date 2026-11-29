#!/system/bin/sh
# translate: calls the user's own OpenAI-compatible endpoint to translate text into the target language.
#
# Runs inside Aira's app process (there is no python3), so it uses only POSIX sh plus a tiny awk JSON parser.
# Arguments are read from $AIRA_ARGS_FILE (JSON); the script also accepts $1 as the argument file path.
# Credentials come from environment variables: AIRA_TRANSLATE_BASE / AIRA_TRANSLATE_KEY / AIRA_TRANSLATE_MODEL
# (Aira's plugin scripts inherit the app process environment, so once these three variables are set in the system, the text never goes through the conversation).

set -u

ARGS="${1:-${AIRA_ARGS_FILE:-}}"
if [ -z "$ARGS" ] || [ ! -f "$ARGS" ]; then
  printf '{"ok":false,"error":"bad_args","message":"no argument file; expected AIRA_ARGS_FILE"}\n'
  exit 0
fi

# ---------- Minimal JSON: read a top-level string value ----------
# json_str <file> <key>: returns the decoded string (\\n \\t \\" \\uXXXX are basically covered), empty if it does not exist.
json_str() {
  awk -v key="$2" '
    { buf = buf $0 "\n" }
    END {
      pat = "\"" key "\"[ \t\r\n]*:"
      if (!match(buf, pat)) exit 0
      i = RSTART + RLENGTH
      n = length(buf)
      # skip whitespace
      while (i <= n) { c = substr(buf, i, 1); if (c != " " && c != "\t" && c != "\n" && c != "\r") break; i++ }
      if (substr(buf, i, 1) != "\"") exit 0
      i++
      out = ""
      while (i <= n) {
        c = substr(buf, i, 1)
        if (c == "\\") {
          d = substr(buf, i + 1, 1)
          if (d == "n") out = out "\n"
          else if (d == "t") out = out "\t"
          else if (d == "r") out = out ""
          else if (d == "\"") out = out "\""
          else if (d == "\\") out = out "\\"
          else if (d == "/") out = out "/"
          else if (d == "u") {
            hex = substr(buf, i + 2, 4)
            # Only the common BMP range is decoded; surrogate pairs are ignored and almost never appear in the source text
            code = 0
            for (k = 1; k <= 4; k++) {
              ch = substr(hex, k, 1)
              v = index("0123456789abcdef", tolower(ch))
              if (v == 0) { code = 63; break }
              code = code * 16 + (v - 1)
            }
            if (code < 128) out = out sprintf("%c", code)
            else if (code < 2048) out = out sprintf("%c%c", 192 + int(code / 64), 128 + code % 64)
            else out = out sprintf("%c%c%c", 224 + int(code / 4096), 128 + int(code / 64) % 64, 128 + code % 64)
            i = i + 4
          } else out = out d
          i = i + 2
          continue
        }
        if (c == "\"") break
        out = out c
        i++
      }
      # What is decoded here is the real text (a newline is a newline), so do not escape it again; escaping is done in one place, where the JSON is output
      printf "%s", out
    }
  ' "$1"
}

json_num() {
  # The argument may be a number or a string (JSON from the model gives either)
  sed -n 's/.*"'"$2"'"[[:space:]]*:[[:space:]]*"\([0-9][0-9]*\)".*/\1/p' "$1" | head -n 1 > /tmp/.jn1
  sed -n 's/.*"'"$2"'"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$1" | head -n 1 > /tmp/.jn2
  A=$(cat /tmp/.jn1); B=$(cat /tmp/.jn2); rm -f /tmp/.jn1 /tmp/.jn2
  [ -n "$A" ] && printf '%s' "$A" || printf '%s' "$B"
}

# ---------- Input ----------
TEXT=$(json_str "$ARGS" text)
TARGET=$(json_str "$ARGS" target)
SOURCE=$(json_str "$ARGS" source)
STYLE=$(json_str "$ARGS" style)
CHUNK=$(json_num "$ARGS" chunk)
# Target language: argument > environment variable AIRA_TRANSLATE_TARGET > English.
# No whitelist: the user can say German, Vietnamese or Swahili and the model recognizes it by itself.
[ -n "$TARGET" ] || TARGET="${AIRA_TRANSLATE_TARGET:-}"
[ -n "$TARGET" ] || TARGET="English"
TARGET_NOTE=""
# When matching aliases, spaces and hyphens are removed (both "Japanese" and "ja" are recognized), but the original value is kept for passing through
NORM=$(printf '%s' "$TARGET" | tr 'A-Z' 'a-z' | tr -d ' _-')
case "$NORM" in
  ja|jp|japanese|nihongo)
    TARGET="Japanese"; TARGET_NOTE="Natural Japanese." ;;
  ko|kr|korean|hangugeo)
    TARGET="Korean"; TARGET_NOTE="Natural Korean." ;;
  en|english)
    TARGET="English"; TARGET_NOTE="Natural English." ;;
  *) TARGET_NOTE="" ;;
esac
[ -n "$CHUNK" ] || CHUNK=1800
# Default 1800; may be lowered to 200, with an upper limit of 6000 (a chunk that is too large makes the model likely to skip parts).
# A value below 200 is not clamped to 200 but falls back to the default: a chunk that is too small only makes the split fragmented.
if [ "$CHUNK" -lt 200 ] 2>/dev/null || [ "$CHUNK" -gt 6000 ] 2>/dev/null; then
  CHUNK=1800
fi

if [ -z "$(printf '%s' "$TEXT" | tr -d ' \t\n\r')" ]; then
  printf '{"ok":false,"error":"empty_text","message":"nothing to translate"}\n'
  exit 0
fi

BASE="${AIRA_TRANSLATE_BASE:-}"
KEY="${AIRA_TRANSLATE_KEY:-}"
MODEL="${AIRA_TRANSLATE_MODEL:-}"
NOTE=""
case "$BASE" in
  http://*|https://*) ;;
  *) BASE=""; NOTE="AIRA_TRANSLATE_BASE is not set; translating with the conversation's own model (no endpoint is called)." ;;
esac

# ---------- Splitting ----------
# Split at blank lines, then line breaks, then sentence-ending punctuation, then a hard cut, breaking at natural boundaries as far as possible to lose less context.
# The work directory is resolved to an absolute path: a relative path (pt/scripts/../work) fails when written from awk, because the awk > redirect does not resolve parent directories.
SELF="$(cd "$(dirname "$0")" 2>/dev/null && pwd)" || SELF=""
[ -n "$SELF" ] || SELF="$(dirname "$0")"
WORK="$SELF/../work"
mkdir -p "$WORK" 2>/dev/null
WORK="$(cd "$WORK" 2>/dev/null && pwd)" || WORK="/tmp"
PART="$WORK/rt-$$.txt"
rm -f "$WORK"/rt-"$$".*.txt 2>/dev/null
LIST="$WORK/rt-$$.list"
# the awk > redirect writes file output line by line: a real line break inside the text would be treated as "a new line" and cut off.
# So encode first (line break -> literal \n, backslash -> \001), let awk handle only single lines, then decode after writing to disk.
enc() { printf '%s' "$1" | awk '{ if (NR > 1) printf "%sn", "\\"; printf "%s", $0 }'; }
printf '%s' "$(enc "$TEXT")" | awk -v max="$CHUNK" -v dir="$WORK" -v pid="$$" -v list="$LIST" '
  # length/substr in the Android awk count bytes, and a CJK character takes 3 bytes;
  # cutting by character would otherwise cut half a character into garbage. Here a map is built from the UTF-8 lead bytes (using string comparison, avoiding the ord pitfall),
  # and length, truncation and taking the k-th character are all done by character. A line that is not valid UTF-8 falls back to bytes.
  function buildmap(s,   i, n, c, o, w) {
    split("", CB); split("", CE)
    o = 0; n = length(s)
    for (i = 1; i <= n; i++) {
      c = substr(s, i, 1)
      if (c < "\200") w = 1
      else if (c < "\340") w = 2
      else if (c < "\360") w = 3
      else w = 4
      if (i + w - 1 > n) return 0
      o++; CB[o] = i; CE[o] = i + w - 1
      i += w - 1
    }
    CLEN = o
    return 1
  }
  function charlen(s) { return (buildmap(s)) ? CLEN : length(s) }
  function charsub(s, a, b,   en) {
    if (!buildmap(s)) return substr(s, a, b)
    if (a < 1) a = 1
    if (a > CLEN || b <= 0) return ""
    en = a + b - 1
    if (en > CLEN) en = CLEN
    return substr(s, CB[a], CE[en] - CB[a] + 1)
  }
  function charat(s, k) {
    if (!buildmap(s)) return substr(s, k, 1)
    if (k < 1 || k > CLEN) return ""
    return substr(s, CB[k], CE[k] - CB[k] + 1)
  }
  # Note: $(...) swallows the trailing newline, so the last line gets no \n appended
  { lines[NR] = $0 }
  END {
    buf = ""; n = 0; pending_blank = ""
    for (r = 1; r <= NR; r++) {
      line = lines[(r)]
      # Remember a blank line first and add it back when the next line really produces a block (otherwise a blank line at the end of a paragraph is lost)
      if (line ~ /^[ \t]*$/) { pending_blank = pending_blank "\n"; continue }
      # Split at sentence-ending punctuation first (ASCII and ideographic/fullwidth punctuation both recognized); length is always counted in characters.
      # When the loop ends, rest being empty = this line is done; the eol flag is computed separately inside the block,
      # and cut==0 is not used to detect the end of a line (the cut of the last block may also be >0, and then it would never finish).
      rest = line
      while (1) {
        # Note: do not write charlen(rest) + charlen(buf); buildmap changes the global CLEN, so calling them one after the other overwrites each other
        if (!buildmap(rest)) { LEN_REST = length(rest) } else { LEN_REST = CLEN }
        if (!buildmap(buf)) { LEN_BUF = length(buf) } else { LEN_BUF = CLEN }
        eol = 0
        if (LEN_REST + LEN_BUF <= max) {
          piece = rest
          rest = ""
          eol = 1
        } else {
          head = charsub(rest, 1, max)
          buildmap(rest); RLEN = CLEN
          cut = 0
          for (k = charlen(head); k > max * 0.5; k--) {
            ch = charat(head, k)
            if (ch == "." || ch == "!" || ch == "?" || ch == "\343\200\202" || ch == "\357\274\201" || ch == "\357\274\237" || ch == ";" || ch == "\357\274\233") { cut = k; break }
          }
          if (cut > 0) {
            piece = charsub(rest, 1, cut)
            if (cut >= RLEN) { rest = ""; eol = 1 }
            else { rest = charsub(rest, cut + 1, RLEN - cut) }
          } else {
            piece = head
            if (max >= RLEN) { rest = ""; eol = 1 }
            else { rest = charsub(rest, max + 1, RLEN - max) }
          }
        }
        buf = buf pending_blank piece
        pending_blank = ""
        buildmap(buf); BUF_NOW = CLEN
        if (BUF_NOW >= max) { n++; f = sprintf("%s/rt-%s.%04d.txt", dir, pid, n); printf "%s", buf > f; close(f); printf "%s\n", f >> list; buf = "" }
        if (eol) break
      }
    }
    if (pending_blank != "" && charlen(buf) > 0) buf = buf pending_blank
    if (charlen(buf) > 0) { n++; f = sprintf("%s/rt-%s.%04d.txt", dir, pid, n); printf "%s", buf > f; close(f); printf "%s\n", f >> list }
  }
'
# Decode each segment back to real text (literal \n -> newline, \001 -> backslash)
if [ -s "$LIST" ]; then
  while IFS= read -r f; do
    [ -f "$f" ] || continue
    sed -e 's/\001/\\/g' -e 's/\\n/\n/g' -e '$ s/\n$//' "$f" > "$f.dec" && mv "$f.dec" "$f"
  done < "$LIST"
fi
PARTS=$(wc -l < "$LIST" 2>/dev/null | tr -d ' ')
[ -n "$PARTS" ] || PARTS=0
[ "$PARTS" -gt 0 ] || { printf '{"ok":false,"error":"split_failed","message":"could not split the text"}\n'; exit 0; }
if [ "$PARTS" -gt 40 ]; then
  rm -f "$WORK"/rt-"$$".*
  printf '{"ok":false,"error":"too_long","message":"%s segments exceeds the 40-segment limit; translate in several rounds (use web_read_page with offset paging)"}\n' "$PARTS"
  exit 0
fi

# ---------- JSON escaping ----------
# JSON escaping: backslash -> quote -> newline/tab. Newlines are converted by awk (the -e options of several seds act in order,
# and deleting \r after converting with sed would remove the \n just written in again, which was hit in practice).
# Tabs are converted too (a bare \t is equally illegal in a JSON string)
jesc() { sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | awk 'BEGIN{first=1} { if (!first) printf "\\n"; first=0; gsub(/\t/, "\\t"); printf "%s", $0 }' ; }

# ---------- No endpoint: hand the split segments back and let the model translate ----------
if [ -z "$BASE" ]; then
  OUT="$WORK/rt-$$.out.json"
  {
    printf '{"ok":true,"mode":"segments","note":"%s","target":"%s","targetNote":"%s","parts":%s,"segments":[' "$NOTE" "$TARGET" "$TARGET_NOTE" "$PARTS"
    i=0
    while IFS= read -r f; do
      [ -f "$f" ] || continue
      i=$((i + 1))
      [ "$i" -gt 1 ] && printf ','
      printf '{"n":%s,"text":"' "$i"
      jesc < "$f"
      printf '"}'
      rm -f "$f"
    done < "$LIST"
    printf ']}\n'
  } > "$OUT"
  cat "$OUT"
  rm -f "$LIST" "$OUT"
  exit 0
fi

# ---------- Calling the endpoint ----------
STYLE_RULE=""
case "$STYLE" in
  literal) STYLE_RULE="Stay close to the structure of the original and translate mostly literally; keep terminology consistent throughout." ;;
  polish) STYLE_RULE="Prioritize readability and allow the word order to change; keep terminology consistent throughout." ;;
  *) STYLE_RULE="Accurate and fluent; keep terminology consistent throughout; keep the original paragraph and list structure." ;;
esac
SRC_RULE=""
[ -n "$SOURCE" ] && SRC_RULE="The source language is $SOURCE. "
SYS="You are a professional translator. Translate the text the user gives you into ${TARGET}. ${SRC_RULE}${STYLE_RULE} ${TARGET_NOTE} Output only the translation: no explanations, no quotation marks, and do not output the original. Keep URLs, code and proper nouns in the original untranslated."

OUT="$WORK/rt-$$.out.json"
: > "$OUT"
AI=0
ERR=""
while IFS= read -r f; do
  [ -f "$f" ] || continue
  AI=$((AI + 1))
  BODY="$WORK/rt-$$.req.json"
  {
    printf '{"model":"%s","temperature":0.2,"messages":[{"role":"system","content":"' "$MODEL"
    printf '%s' "$SYS" | jesc
    printf '"},{"role":"user","content":"'
    jesc < "$f"
    printf '"}]}'
  } > "$BODY"

  CODE=$(curl -s -o "$WORK/rt-$$.resp.json" -w '%{http_code}' \
    --max-time 90 -H 'Content-Type: application/json' \
    -H "Authorization: Bearer $KEY" \
    --data-binary "@$BODY" "$BASE" 2>/dev/null)
  CODE=${CODE:-000}
  case "$CODE" in
    2??) ;;
    *)
      ERR="HTTP $CODE $(head -c 300 "$WORK/rt-$$.resp.json" 2>/dev/null | tr -d '\n')"
      break ;;
  esac

  # choices[0].message.content (a string). reasoning_content sometimes comes first; cutting to after message first is more reliable
  TR=$(awk 'BEGIN { RSTART = 0 }
    {
      buf = buf $0 "\n"
    }
    END {
      pos = index(buf, "\"message\"")
      if (pos > 0) buf = substr(buf, pos)
      if (!match(buf, "\"content\"[ \t\r\n]*:[ \t\r\n]*\"")) exit 0
      i = RSTART + RLENGTH
      n = length(buf)
      out = ""
      while (i <= n) {
        c = substr(buf, i, 1)
        if (c == "\\") {
          d = substr(buf, i + 1, 1)
          if (d == "n") out = out "\n"
          else if (d == "t") out = out "\t"
          else if (d == "r") out = out ""
          else if (d == "\"") out = out "\""
          else if (d == "\\") out = out "\\"
          else if (d == "/") out = out "/"
          else if (d == "u") {
            hex = substr(buf, i + 2, 4)
            code = 0
            for (k = 1; k <= 4; k++) {
              ch = substr(hex, k, 1)
              v = index("0123456789abcdef", tolower(ch))
              if (v == 0) { code = 63; break }
              code = code * 16 + (v - 1)
            }
            if (code < 128) out = out sprintf("%c", code)
            else if (code < 2048) out = out sprintf("%c%c", 192 + int(code / 64), 128 + code % 64)
            else out = out sprintf("%c%c%c", 224 + int(code / 4096), 128 + int(code / 64) % 64, 128 + code % 64)
            i = i + 4
          } else out = out d
          i = i + 2
          continue
        }
        if (c == "\"") break
        out = out c
        i++
      }
      # Escaping: in the decoded string a newline is a real newline; here out is only used to assemble the JSON file (it is then read back with cat / put into the JSON below)
      gsub(/\r/, "", out)
      gsub(/\\n/, "\001", out)   # a literal backslash + n is set aside first so it is not escaped again by the step below
      gsub(/\n/, "\\\\n", out)
      gsub(/\t/, "\\\\t", out)
      gsub(/\001/, "\\\\n", out)
      printf "%s", out
    }
  ' "$WORK/rt-$$.resp.json")

  if [ -z "$(printf '%s' "$TR" | tr -d ' \t\n\r')" ]; then
    # Some compatible endpoints reject a system message: put the instruction directly into the user message and try once more
    BODY2="$WORK/rt-$$.req2.json"
    {
      printf '{"model":"%s","temperature":0.2,"messages":[{"role":"user","content":"'
      printf '%s\n\n---\n' "$SYS" | jesc
      jesc < "$f"
      printf '"}]}'
    } > "$BODY2"
    CODE=$(curl -s -o "$WORK/rt-$$.resp.json" -w '%{http_code}' \
      --max-time 90 -H 'Content-Type: application/json' \
      -H "Authorization: Bearer $KEY" \
      --data-binary "@$BODY2" "$BASE" 2>/dev/null)
    CODE=${CODE:-000}
    case "$CODE" in
      2??) ;;
      *) ERR="HTTP $CODE $(head -c 300 "$WORK/rt-$$.resp.json" 2>/dev/null | tr -d '\n')"; break ;;
    esac
    TR=$(awk '{
      buf = buf $0 "\n"
    }
    END {
      pos = index(buf, "\"message\"")
      if (pos > 0) buf = substr(buf, pos)
      if (!match(buf, "\"content\"[ \t\r\n]*:[ \t\r\n]*\"")) exit 0
      i = RSTART + RLENGTH
      n = length(buf); out = ""
      while (i <= n) {
        c = substr(buf, i, 1)
        if (c == "\\") { d = substr(buf, i + 1, 1); if (d == "n") out = out "\n"; else if (d == "t") out = out "\t"; else if (d == "\"") out = out "\""; else if (d == "\\") out = out "\\"; else out = out d; i = i + 2; continue }
        if (c == "\"") break
        out = out c; i++
      }
      printf "%s", out
    }' "$WORK/rt-$$.resp.json")
  fi

  [ -n "$TR" ] || { ERR="empty_translation (the endpoint response has no content)"; break; }
  # Add only one newline between segments; newlines inside a segment are kept as the model gave them
  [ "$AI" -gt 1 ] && printf '\n' >> "$OUT"
  # The model sometimes writes a newline as a literal backslash + n: when assembling the large text, always restore them to real newlines
  printf '%s' "$TR" | tr -d '\r' | sed 's/\\n/\n/g' >> "$OUT"
done < "$LIST"

if [ -n "$ERR" ]; then
  rm -f "$WORK"/rt-"$$".*
  printf '{"ok":false,"error":"api_failed","message":"%s"}\n' "$(printf '%s' "$ERR" | jesc)"
  exit 0
fi

{
  printf '{"ok":true,"mode":"translated","target":"%s","calls":%s,"translation":"' "$TARGET" "$AI"
  jesc < "$OUT"
  printf '"}\n'
} > "$OUT.json"
cat "$OUT.json"
rm -f "$WORK"/rt-"$$".*

if [ "$AI" -gt 0 ] && [ "$AI" -gt 3 ]; then
  # The result is complete only if all segments succeeded; if one segment failed, the loop above already broke out
  :
fi
exit 0
