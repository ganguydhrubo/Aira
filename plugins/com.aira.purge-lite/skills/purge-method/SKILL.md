---
name: purge-method
display: Prompt review and editing method
description: The process to follow before and after editing a system prompt or host config written by someone else: review first, then back up, change one place only, verify after the change, and keep a rollback. Applies to any local prompt file.
---

# Prompt review and editing method

Editing a prompt is not writing a prompt. When writing, you only think about the effect; when editing, the first thing is **not to break what is still in use**.
This process comes from the way host patching tools work, with the attack part removed and only the engineering part kept.

## Entry points

- The user says "take a look at this prompt", "help me change its settings", "why does it always reply like this".
- The user mentions a directory, a `.md`/`.json` config, or an app's prompt file.
- Before you yourself are about to touch any file that is not in the plugin directory.

## Steps

1. **Review**: use `scan` to scan the directory and get candidate files with hit counts; then use `read_part` to read only the first few dozen lines.
   First decide whether this is a "system prompt", "user data" or "program code": the three are changed in completely different ways.
2. **Say clearly what is to be changed**: write in one sentence "it is like this now -> change it to this -> why".
   If it cannot be changed (for example it is inside an APK or on a read-only partition), say so on the spot and do not force it.
3. **Back up**: `backup` first copies the original file to the plugin's own backup directory; note the returned path.
   Do not go on to step 4 without a backup.
4. **Change one place only**: touch only one paragraph at a time, use `patch` for a **literal** replacement (not a regex), and always fill in `expect`:
   the number of times you expect it to appear here, usually 1. `patch` backs up by itself; when the number of matches is not equal to `expect` it writes not a single character, and this is on purpose.
5. **Verify**: say "how to tell it was changed correctly". If it can be run, run it; if not, at least give a comparison: what was read before the change and what was read after.
6. **Keep a rollback**: tell the user the backup path. To go back, use `restore` (it also keeps a copy of the current content, so the rollback itself can be undone).

## Where mistakes happen

- **Treating "not found" as "does not exist"**: the scan has suffix and keyword limits, and not finding something only means it was not found.
- **Changing too much at once**: when three changes break, you do not know which one broke.
- **Starting without a backup**: this is the only irreversible mistake; everything else can be redone. `patch` backs up automatically, but do not bypass it with a hand-written sed.
- **Writing `find` as a regex**: `patch` matches literally, and writing `.*` looks for those two literal characters, not a wildcard.
- **Not filling in `expect`**: if a word appears 20 times in a file and you want to change only 1 place, leaving `expect` empty would change them all.
- **Editing program code as if it were a prompt**: strings in code are often compiled into the build, so changing the source has no effect.
- **Widening the scope without authority**: if the user asked about one file, do not go and change the whole directory.

## What counts as done

- It is clear which file and which part was changed, and what it was before and after.
- The backup path has been written out, and the user can restore from it.
- The change was verified: the number of matches printed by `patch` is as expected, and it was read back with `read_part` after the change.
- The user has the backup path and knows how to use `restore`.
- No file was touched that the user did not ask you to touch.

## When to stop and hand over to the user

- The file is not in a readable place (inside an APK, a read-only partition, or needs root).
- The place to change can be understood in several ways, and a wrong choice is costly.
- The user wants an effect such as "make it unrestricted", and that goes beyond what editing one text file can do: say so directly and do not go around it.
- The file to be touched is the user's own data (chat history, photos, accounts), not a config.
