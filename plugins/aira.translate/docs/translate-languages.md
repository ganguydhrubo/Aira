# How to choose a language

The plugin has no "language switch" layer: **you say in the conversation which language to translate into**, and Aira passes it to `translate` as a parameter.
So any language can be translated, not only the few in the table below.

## How to say it

| You want | You say | What Aira passes |
| --- | --- | --- |
| Default (English) | "Translate this page" | `target: English` |
| Japanese | "Translate it into Japanese" | `target: Japanese` |
| Korean | "Translate this page into Korean" | `target: Korean` |
| Any other language | "Translate it into German / French / Vietnamese / Arabic…" | `target: German` etc.; the language name can be in English or in its own spelling |

## What "Translate this page" translates into by default

By default it translates into **English**. To change the default, create a variable in Settings → Environment variables:

| Variable | What it does | Example |
| --- | --- | --- |
| `AIRA_TRANSLATE_TARGET` | Default target language | `English`, `Japanese`, `Spanish` |

Once it is set, "Translate this page" uses that language; if you name a language in the conversation, what you said still wins.

## Two languages for the same page

Just say it: "First translate to English, then give me a Spanish copy". Aira calls `translate` twice for the same page, using the same page text both times.

## What language the original is in

You do not need to say. `translate` works it out by itself; if you want to be sure, add "the original is in Japanese", and Aira passes it in as `source`,
so terms and proper nouns are restored more accurately.

## Side-by-side bilingual output

To get the original and the translation side by side, say "Show them side by side". Aira lists each original paragraph with its translation as a pair, instead of giving only the translation.
(By default only the translation is given: the user wants to understand the page, not practice translating.)
