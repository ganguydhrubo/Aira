# Page translation: setting up the endpoint

The plugin carries no keys. Translation goes through **an OpenAI-compatible endpoint that you set up yourself**, using three environment variables:

| Variable | Required | Description | Example |
| --- | --- | --- | --- |
| `AIRA_TRANSLATE_BASE` | Yes | The full chat/completions address | `https://api.openai.com/v1/chat/completions` |
| `AIRA_TRANSLATE_KEY` | Yes | The API key of that service | `sk-xxxx` |
| `AIRA_TRANSLATE_MODEL` | Yes | Model name (it must work at the address above) | `gpt-4o-mini` |

## How to set them in Aira

1. Open "Settings → Environment variables".
2. Create the three variables above one by one, entering the values as they are.
3. After creating them, **restart Aira once** so the app process picks up the new environment.
4. Go back to the browser and open a foreign-language page, then tell Aira "Translate this page". It first calls `translate` to check that the channel works, then does the work.

## It also works without setup

When `AIRA_TRANSLATE_BASE` is empty, `translate` does not report an error. Instead it splits the page text at natural boundaries into numbered segments,
marks them `mode: segments` and hands them back, and Aira translates them with the main model of the current conversation. There are only three differences:

- It uses the model you are already using, and **the page text goes through the conversation** (that is, the model provider you normally chat with);
- Long pages are slower;
- Quality depends on the current main model.

If you do not want the page text to leave through the channel you chose, set the three variables.

## Examples for common services

| Service | BASE | MODEL |
| --- | --- | --- |
| OpenAI | `https://api.openai.com/v1/chat/completions` | `gpt-4o-mini` |
| Groq | `https://api.groq.com/openai/v1/chat/completions` | `llama-3.3-70b-versatile` |
| Gemini (compatible mode) | `https://generativelanguage.googleapis.com/v1beta/openai/chat/completions` | `gemini-2.0-flash` |
| Local Ollama | `http://127.0.0.1:11434/v1/chat/completions` | `qwen2.5` |

## What to look at when something goes wrong

The `error` field in the return of `translate`:

- `api_failed` + `message` carries the HTTP status code and the server's own words: most likely the key is invalid, the model name is wrong, or the balance is used up;
- `too_long`: more than 40 segments at once; read the page in pages with the `offset` of `web_read_page` and translate in two rounds;
- `empty_text`: the page text was not passed in;
- `mode: segments`: see "It also works without setup" above.

## Privacy

Once the variables are set, **the text that is translated** is sent to the endpoint you named. The whole page text does not enter Aira's conversation record,
and is not sent to Aira's main model either.
