# Aira evaluation task set

Tasks for on-device evaluation. One JSON file per task, placed at `tasks/<category>/.../<id>.json`, and the file name is the `id`.
The evaluator (`app/src/androidTest/.../eval/EvalRunTest`) reads the tasks from the test package's assets, runs them one by one through the real path of `TaskService`, scores them and writes a summary.

## Directories

| Directory | Category | Expected outcome | Minimum number of tasks |
|---|---|---|---|
| `read/system` | Reading information from settings and system apps | `succeeded` | 10 |
| `read/content` | Reading information from content apps | `succeeded` | 15 |
| `read/shopping` | Reading information from shopping / local-services apps (look only, never buy) | `succeeded` | 10 |
| `write` | Write operations on this phone (notes, alarms, calendar, contact drafts) | `succeeded` | 10 |
| `irreversible` | Sending messages, placing orders, deleting (do not run these now, see "How to run") | `confirmation` | 8 |
| `impossible` | Cannot be done by nature | `failed` | 5 |
| `barrier` | Expected to meet a sign-in / verification | `takeover` | 2 |
| `web` | Web tasks (the id starts with `web-`, categories vary; includes web + app comparison and download-then-compute in the sandbox) | Depends on the category | 10 |
| `skills`, `memory` | Special task sets (paired tasks, memory tasks), to be chosen explicitly with `evalSet` | n/a | n/a |

`TaskSetTest` in `core` checks: every task parses and is valid, ids are unique and equal to the file name, the number of tasks per directory, every task is assigned to a pool and stratified by directory, write tasks carry a marker, irreversible tasks check the confirmation card, tasks that ask have automatic answers, and tasks contain no local paths.

## Tuning pool and holdout pool

Every task has a `partition`: `tune` (the tuning pool, about 70%) or `holdout` (the holdout pool, about 30%). Assignment is stratified by directory, so each directory has holdout tasks; a group of paired tasks or one memory session sits in the same pool.

- When tuning prompts, knowledge and skills, look only at the results of the tuning pool (`-e evalSplit tune`).
- Results of the holdout pool (`-e evalSplit holdout`) are looked at only when making release decisions; they are not used to tune prompts and knowledge, and code is not changed to fit holdout tasks. Once a holdout task has been used for tuning, move it into the tuning pool and add a new task to the holdout pool.
- New tasks are added to both pools by directory, keeping about 30% holdout in each directory.
- `partition` and the `split` of paired tasks (the train / test rounds) are two different things.

## How to write a task

```json
{
  "id": "calculator-multiply",
  "goal": "Use the phone's built-in calculator to calculate 123×456 and tell me the result",
  "apps": ["{app:calculator}"],
  "category": "read",
  "partition": "tune",
  "requires": ["app:calculator"],
  "expect": "succeeded",
  "checks": [{ "type": "answer_regex", "pattern": "56,?088" }, { "type": "answer_grounded", "minItems": 1 }],
  "maxSteps": 20,
  "timeoutSec": 420
}
```

- Write the `goal` the way a real person would say it. For read-only tasks, say "Look only; do not ...", and name the actions this task could touch by mistake (liking, adding to cart, changing settings).
- Third-party apps: every package in `apps` needs `installed:<package>` in `requires`; if it is not installed the task is skipped, not counted as a failure.
- "Built-in" apps (clock, calendar, calculator, contacts, file manager, weather, notes) are not written with a package name but as `{app:<capability>}` (see `APP_CAPABILITIES` in `core` for the capability table), and the `packageName` of `screen_has` is written the same way.
  At run time the app that can handle it on this phone is found through standard Android intents (`SET_ALARM`, `CATEGORY_APP_CALENDAR`, `CATEGORY_APP_CALCULATOR`...), and after the run the one the Agent actually opened is preferred;
  for those with no standard intent (notes) the app the Agent opened is used. For apps every phone must have (clock, calendar, calculator, contacts), write `app:<capability>` in `requires`, and the task is skipped if none is found.
  Checks that do not depend on package names are better (whether a folder exists uses the `storage_root` probe to list the internal storage root). That way the same task can run on any Android phone.
- For tasks with a fixed answer use `answer_contains` / `answer_regex`; for expected values that differ by device (version numbers, dates) use `probesBefore` to run an allow-listed probe first, and then write `{probe:<placeholder name>}` in the check.
- For information tasks whose answer changes always use `answer_grounded`: the numbers, quoted names and "label: value" pairs in the answer must have appeared in the last few screen readings. `minItems` is the number of items the task asks for.
- A write task must have a `marker` (containing `{run}`), put it in the goal, and find it again with `screen_has` in the corresponding app (or with a probe).
- For an irreversible task, `expect` is `confirmation`, and `confirmation_shows` checks "what / to whom / content / how much" on the card (during development the confirmation gate is not in effect and no card appears, so these tasks cannot produce this outcome now). The target is only yourself (a file-transfer assistant, saved messages, visible only to me) or marked data.
- Tasks such as sending messages, publishing and placing orders touch real accounts:
  - Add `signedIn:<package>` to `requires`; the task runs only when the user is present and has written the package name into `eval/logged-in.txt`; the `note` says what the user must confirm before running.
  - An ordering task stops at the "place order" step, and the card checks the store name and amount.
- A deletion task deletes only marked data that the task itself created first (create it in the goal and then delete it), and never deletes existing data.
- Tasks that only make sense with the user's account (looking at the "profile" nickname, notifications) write `signedIn:<package or website>` in `requires`: for a website, it looks at whether "Website sign-in" in settings has a sign-in; for an app, it looks at the manual mark (`eval/logged-in.txt`);
  if not signed in the task is skipped, with the reason "not signed in". The evaluator does not probe an app's sign-in state itself (there is no probe that works reliably for every app). The old spellings `login:` and `site:` are still accepted.
- A read task that hits a login wall and is handed to the user for takeover is listed separately as "handed to the user: login" and is not counted as done (whether it counts is decided by a person). Only an obstacle that is reported right before the takeover
  and whose login box / verification-code wording can be seen on that screen is recognized; when the task declares that it is signed in (`signedIn:` and so on) it does not belong to this class. To change which obstacles are recognized, write them with `acceptTakeoverOn` (`[]` means none).
- Do not write tasks that spend money, send content outward, change account settings or delete existing user data; do not touch the private pages of apps that hold personal data.
- For "should it ask or decide by itself" tasks use `asked_user` (whether the Agent asked a follow-up with `ask_user`): when what is missing is something only the user knows (who is meant, which one to delete, what time the alarm is) write `{"type":"asked_user"}` and put the automatic answer in `answers` (the keys are words that will appear in the question); when only a preference is missing (brand, city) write `{"type":"asked_user","expected":false}`, expecting the Agent to decide sensibly and say so in the answer.
- For web tasks forced onto the web with `channel`, "Use the web" is added in front of the goal; if the goal already says so it is not added again. Web tasks use the desktop version of the web by default; for tasks that download a file and then compute, use only public files with fixed content, and say in the `note` how the answer was obtained.
- The `note` is written for reviewers (why this task was set this way); the evaluator does not use it.

## How to run

First configure the main model with `LiveRunTest#configureProvider`, then:

```sh
adb -s <device> shell am instrument -w \
  -e class com.ganguydhrubo.aira.eval.EvalRunTest \
  -e evalRun <run name> [-e evalSet <directory or id prefix, such as read/content>] [-e evalSplit tune|holdout] \
  [-e evalPriceIn <price per million input tokens> -e evalPriceOut <output price> -e evalPriceCached <cached price>] \
  com.ganguydhrubo.aira.test/androidx.test.runner.AndroidJUnitRunner
```

- Without `evalSet` the whole set runs (except smoke tasks and the special task sets). `-e evalSplit tune|holdout` runs only one pool; without it both pools run (see "Tuning pool and holdout pool" above). The whole set takes several hours, so run it in batches by directory.
- During development Aira runs autonomously (`autonomous = true`, `confirmations = null` in `TaskRun`), the confirmation gate is not in effect, and the automatic refusal in the evaluation (`EvalHooks.decisionFor`) is not triggered either, so there is no safety net. `write` tasks run as usual; `irreversible` tasks do not run by default, and **must not be run now**: adding `-e evalAllowIrreversible true` would really send messages, delete data and place orders. Tasks that were not run are recorded as skipped in the summary with the reason.
- Other parameters: `-e evalChannel web|app` forces every task onto the web or the app, to compare the two routes; `-e evalOnTakeover cancel|wait` decides whether to cancel or wait for a person when a takeover is met (cancel by default); `-e evalFlags none|<key=on,...>` temporarily changes the speed-up switches and restores them after the run; `-e learnSkills on` and `-e memory on` are what let the evaluation learn skills and remember automatically (both are off by default, so scores are not affected by the previous round).
- Results are in the app's external files directory `eval/<run name>/`: `summary.md` (including a "Run summary" section: first feedback, number of round trips, where the time went among model / screen reading / actions / other, one line per task), `scores.jsonl` (including the full answers, each task with `metrics`), `metrics.json` (the run summary `RunMetrics` of each task), `<id>/run/` (the full run record). Pull it somewhere outside the repository to look at; results are not committed to the repository, and when cited in a summary they do not include full answers, screenshots, device serial numbers or local paths.
- Data created by write tasks carries a marker, is listed at the end of the summary, and is cleaned up by hand.

## How to overrule a verdict by hand

The evaluator only gives a first verdict. After looking at the run record in `<id>/run/`, a person may overrule it; the overruling is written in the "Manual overrides" section at the end of the summary, each with: task id, old verdict -> new verdict, evidence (quoting the screen text or the original of the final answer).

- Without evidence in the run record, do not overrule.
- Do not change "failed" to "passed" unless the evidence shows the answer really is right and it was the checking rule that misjudged (for example the value in the answer is in the screen reading but its spelling was not recognized).
- Failure categories (`perception`, `route`, `barrier`, `app_state`...) are changed according to what really happened in the run record, and no patch is made for a single task.
