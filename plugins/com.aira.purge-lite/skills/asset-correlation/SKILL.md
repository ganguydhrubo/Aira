---
name: asset-correlation
display: Lead correlation ledger
description: Organize the public leads already collected into a relationship table: how the same domain, company, product or person correspond, a timeline, and records that contradict each other. No request is sent; it only organizes and judges.
---

# Lead correlation ledger

After a dozen or so leads have been collected, the hard part is no longer searching further, but **knowing which item and which item are the same thing**.
This process only organizes: it links the entries in the ledger, marks the strength of the evidence and points out contradictions.

## Entry points

- The ledger already has ten or more entries, and the user asks "how are these related" or "what is the overall picture".
- The same subject has several names, several domains or several product lines that look alike but may not be.
- Two sources say conflicting things, and a judgment is needed on which is more credible.

## Steps

1. **Extract entities first**: pull out the companies, products, domains, people and points in time that appear in the ledger, one row for each.
2. **Link only what has evidence**: the basis for a link must come from a record in the ledger (with a link). Anything linked because "the names look alike" is marked as a **guess** and is not merged into the facts.
3. **Mark the timeline**: order the events of the same entity by time; if the time is unknown, write "time unknown" and do not put it in the middle as filler.
4. **Mark contradictions**: when two sources say different things, keep both, write each one's source and the point of difference, and do not reconcile them for them.
5. **Grade**: `confirmed` (two independent sources) / `single source` / `guess` (indirect evidence) / `doubtful` (counter-evidence).
6. **Close out as a table**: one row per entity and one row per relationship, with the source after each relationship. Use `ledger` to add any new conclusion entries.

## Where mistakes happen

- **Treating co-occurrence as causation**: two domains on the same IP only show "the same server", not "the same company".
- **Filling a gap with a guess**: if one link in the chain is missing, write that it is missing and do not add a "probably" on the side.
- **Ignoring time**: if the same entity was renamed or changed owner, records from different periods cannot be merged into one.
- **Over-merging**: merging into one because the names are similar makes the whole table wrong from the root.
- **Keeping only conclusions and not counter-evidence**: counter-evidence often carries more information than supporting evidence.

## What counts as done

- Every relationship can be traced back through the ledger to its source.
- Guesses and facts are separated in the table, and it is clear at a glance which ones still need more evidence.
- Contradictions are not smoothed over but written out.
- After reading it, the user can say "which few items are most worth investigating further".

## When to stop and hand over to the user

- At a key node only guesses remain, and linking further would be making up a story.
- Internal material is needed to judge (equity, contracts, personnel): public channels cannot reach this.
- The user wants "how to use this relationship" rather than "what this relationship is": that is beyond organizing, so say so directly.
- Personal identity information is involved: stop at public positions and public identities.
