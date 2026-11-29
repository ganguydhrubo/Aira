---
name: passive-recon
display: Public information search
description: Investigate using public data sources only: official sites, public announcements, certificate transparency logs, encyclopedias, news and public databases. No probe request is ever sent to the target host, and every lead must leave a source link that can be opened.
---

# Public information search

This is a **look-only** investigation process: no scanning, no brute forcing, no login attempts, and no attack request of any kind.
It does only one thing: turn information scattered across public places into a ledger that someone else can check.

## Entry points

- The user asks you to look into a company, a product, a person or a domain, and the information may be spread over several public sources.
- The user asks "does this claim have a source" or "help me verify this".
- You have already searched three or four rounds in one investigation and no longer remember which item came from where.

## Steps

1. **Fix the questions first**: write "what is to be found out" as three to five questions that can be answered. If something cannot be found out, say so on the spot and do not change the goal while investigating.
2. **Use public sources only**, in this order of priority: official websites and announcements -> public government/regulatory information -> certificate transparency logs (crt.sh) -> mainstream news -> encyclopedias and public databases -> community discussion (as a lead only, never as a conclusion).
3. **Enter every lead into the ledger on the spot**: record one with `ledger`, and it must have a `source` link. Anything without a link, however reasonable, may not be written in.
4. **Cross-check**: each fact needs at least two sources that **do not copy from the same press release**; with only one source, mark it "single source".
5. **Close out**: group the ledger by question and write "confirmed / single source / doubtful / not found"; write down what was not found too.
6. **Deliver**: the ledger path + the conclusions + the source for each conclusion.

## Where mistakes happen

- **Treating a search snippet as the original**: a snippet drops qualifiers. Open the original and read it, then record it.
- **Forgetting that this is "no packets sent"**: once you start scanning ports, trying logins or running directory dictionaries, you have already gone out of bounds. None of that is done here.
- **The source is a repost**: three sites reposting the same article are still one source.
- **Writing "not found" as "does not exist"**: the former is an investigation result and the latter is a conclusion, and they are very different.
- **Writing the ledger as an essay**: one line per entry, fact + source, is enough.

## What counts as done

- Every entry in the ledger has a source that can be opened; `ledger` does not accept an entry without a link.
- The conclusions are divided into the four levels "confirmed / single source / doubtful / not found", and no inference is mixed into the confirmed ones.
- The user can follow the ledger and check it again by themselves.
- No probe request was sent to the target host at any point.

## When to stop and hand over to the user

- The subject involves personal privacy (home address, phone number, ID number, family members): do only public identity and public positions, and stop there.
- The user wants "can I get in" or "are there vulnerabilities": that is a second-tier capability that needs written authorization, so say directly that it cannot be done.
- The sources contradict each other and none can be disproved.
- A paid database or internal material is needed to continue.
