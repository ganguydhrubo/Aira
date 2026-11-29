---
name: page-translate
description: Translate the foreign-language web page being viewed in Aira's browser into the language the user wants (English by default, or Japanese, Korean or any other language). Use when the user says "translate this page", "what does this page say, translate it", "translate it into Japanese", "translate this foreign text". Also used to translate only a short piece of text the user has selected.
---

# Page translation

The plugin `aira.translate` is already installed. The tool `plugin_aira_translate_translate` (the user must approve it once the first time it is called in a task) does the splitting and translating,
and this skill only covers the "read the page -> translate -> how to present it to the user" part.

## 1. Read the page first

Try in order and stop at the first that works:

1. **The user selected some text** -> translate only the selected part (pass it directly in step 2, do not read the whole page).
2. `web_read_page` (set `maxChars` to `30000`): reads the whole text of the current tab. If the text is longer than 30000 characters, keep reading with the returned `nextOffset`.
3. `web_read_page` is unavailable (returns `background_read_unavailable` or `page_not_loaded`) -> use `run_command` to fetch the HTML and then extract the text:
   ```
   curl -sL --max-time 30 "<page URL>" | sed -e 's/<script[^>]*>.*<\/script>//g' -e 's/<[^>]*>/ /g' | tr -s ' \n' ' \n'
   ```
   A page that needs a signed-in state cannot be read this way; tell the user directly: "This page needs a sign-in, so I cannot translate it in the conversation; please paste a section here."

Do not take the screenshot + look-at-the-image route: it is slow and inaccurate.

## 2. Translate

Decide the target language first: **if the user said one, use it; if not, use English**:

- "Translate this page" -> `target: English`
- "Translate it into Japanese" -> `target: Japanese`
- "Translate it into Korean / German / Vietnamese ..." -> pass the word they used as it is, `target: Korean` / `German` / `Vietnamese` all work
- They want two at once ("one copy in English and one in Spanish") -> call twice with the same page text and a different `target`

Do not translate the language name yourself before passing it; pass it as the user said it, and the script normalizes it (Japanese, Korean and English have aliases;
other languages are handed to the model as they are). English is used only when the user named no language and no default is configured.

Call `plugin_aira_translate_translate`:

- `text`: the page text, **passed whole and unchanged** (no need to split it yourself; the plugin splits at natural boundaries, one endpoint call per segment).
- `target`: fill it by the "decide the target language first" rule above; leave it empty only if the user did not say (the script falls back to `AIRA_TRANSLATE_TARGET`, then to English).
- `source`: fill it if you can tell (`English`, `Japanese`), leave it empty if you cannot.
- `style`: usually empty; if the user explicitly asks for "literal", use `literal`; for "reads smoothly", use `polish`.

Call it once per task (twice if the user wants two languages). **Do not** split the text into many calls: splitting and rate limiting are done inside the plugin.

The return comes in two kinds:

- `mode: "translated"` -> use the `translation` field directly.
- `mode: "segments"` -> the user has not set up a translation endpoint yet. Then **translate it yourself**: put the translated segments back together by `n`,
  keep terms and proper nouns consistent, and leave URLs, code and names in the original as they are. After translating, add one sentence at the end of the reply:
  "This was translated by the main model in the conversation. To keep the page text out of the conversation and make it faster and cheaper, set the three environment variables as described in `translate_setup`."

On an error, look at `error`:

- `api_failed` -> pass the HTTP status code and the server's own words in `message` to the user **as they are** (most likely the key is invalid or the model name is wrong),
  then ask whether they want to set it up again; do not retry the same error again and again.
- `too_long` -> the page is too long; read it in pages with the `offset` of `web_read_page`, translate about 20,000 characters at a time, and keep reading the next page afterwards.
- `empty_text` -> the page text was not read; go back to step 1.

## 3. How to present it to the user

What the user wants is "to understand this page", not a report. By default give it like this:

1. The first line is a **one-sentence conclusion**: what the page is about (judge from the first paragraph and the title; do not invent content that is not in the title).
2. Then give the translation following the original's sections/paragraphs. **For a long page (more than 3000 characters of text) do not paste the whole thing**: give "the full translation of the first 3 to 5 paragraphs + a one-sentence summary of each later section",
   and ask at the end "Which section should I translate in full?"
3. A short page (within 3000 characters) can be pasted whole, keeping the original's sub-headings and lists.
4. Glossaries/data/dates: **do not change a single** number, URL, code or product model in the original.

Things **not** to do: do not say things like "I cannot access web pages" (try step 1 first); do not paste a big block of the original and then the translation (the user wants the translation only);
do not add your own comments inside the translation; do not summarize in stock phrases like "This article discusses..." - just translate.

## 4. Things you can do after translating

- The user says "save it so I can read it later" -> write the translation into a workspace file with `write_file` and give the file name in the reply.
- The same page is translated again and again -> remind them "I just translated this page" and give the last result directly.
- The user asks "how do I make it translate faster / without going through the conversation" -> call `plugin_aira_translate_translate_setup` and read the three environment variables in it to them.
- The user asks "which languages can it translate" or "how do I change the default language" -> call `plugin_aira_translate_translate_languages` and answer as it says.
