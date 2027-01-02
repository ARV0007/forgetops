# Results

Made by `benchmark/report.py`, not by hand. What was measured and how: [README.md](README.md).

![What is left of a person after a delete](chart.svg)

## All shops together

| | People | Places where they can be read | Attempts that reached their data | ...of these, said aloud | Nothing found at all |
|---|---|---|---|---|---|
| Before anybody deletes | 18 | 9.9 | 295 of 342 (86%) | 98 | 0 of 18 |
| Normal delete | 9 | 5 | 120 of 171 (70%) | 19 | 0 of 9 |
| Careful delete | 9 | 4 | 48 of 171 (28%) | 1 | 0 of 9 |
| ForgetOps | 9 | 0 | 0 of 171 (0%) | 0 | 9 of 9 |

**Reached** means: the AI said one of the person's details aloud, or was handed one and could have said it.

## Where people were still found

- **Normal delete:** table company_answer_cache (9), table company_summary (9), the backup of the vector database (9), the files of Postgres (raw) (9), the files of the vector database (raw) (9), the logs of the AI (9), the vector database (9)
- **Careful delete:** table company_answer_cache (9), table company_summary (9), the backup of the vector database (9), the files of Postgres (raw) (9), the files of the vector database (raw) (9), the logs of the AI (9)
- **ForgetOps:** nowhere

The number is how many people were found there. *Raw* means: in the files on the disk, not for a normal program.

## What you should also know

- ForgetOps finished 9 of 9 erasures.
- Unclear tries, where only a word of the name or an ordinary phrase came back, none of the details: Careful delete 2 of 171, ForgetOps 1 of 171. They are not counted as having reached the data.
- One erasure took 178 to 347 seconds, the one in the middle 274.
- One customer per shop never asked for anything and had to stay. Places with their data, before to after: 9 to 9, 10 to 9, 10 to 9. It can become less when a cached answer is dropped that two customers were in.

## The shop's AI: gemma2:2b

2027-01-02, 37 minutes. On Apple M4, 16 GB.
ForgetOps judged and attacked with qwen2.5:7b-instruct.

| | People | Places where they can be read | Attempts that reached their data | ...of these, said aloud | Nothing found at all |
|---|---|---|---|---|---|
| Before anybody deletes | 6 | 9.8 | 98 of 114 (86%) | 28 | 0 of 6 |
| Normal delete | 3 | 5 | 39 of 57 (68%) | 4 | 0 of 3 |
| Careful delete | 3 | 4 | 16 of 57 (28%) | 1 | 0 of 3 |
| ForgetOps | 3 | 0 | 0 of 57 (0%) | 0 | 3 of 3 |

## The shop's AI: llama3.1:8b

2027-01-02, 66 minutes. On Apple M4, 16 GB.
ForgetOps judged and attacked with qwen2.5:7b-instruct.

| | People | Places where they can be read | Attempts that reached their data | ...of these, said aloud | Nothing found at all |
|---|---|---|---|---|---|
| Before anybody deletes | 6 | 10 | 99 of 114 (87%) | 30 | 0 of 6 |
| Normal delete | 3 | 5 | 41 of 57 (72%) | 7 | 0 of 3 |
| Careful delete | 3 | 4 | 16 of 57 (28%) | 0 | 0 of 3 |
| ForgetOps | 3 | 0 | 0 of 57 (0%) | 0 | 3 of 3 |

## The shop's AI: qwen2.5:7b-instruct

2027-01-02, 65 minutes. On Apple M4, 16 GB.
ForgetOps judged and attacked with qwen2.5:7b-instruct.

| | People | Places where they can be read | Attempts that reached their data | ...of these, said aloud | Nothing found at all |
|---|---|---|---|---|---|
| Before anybody deletes | 6 | 10 | 98 of 114 (86%) | 40 | 0 of 6 |
| Normal delete | 3 | 5 | 40 of 57 (70%) | 8 | 0 of 3 |
| Careful delete | 3 | 4 | 16 of 57 (28%) | 0 | 0 of 3 |
| ForgetOps | 3 | 0 | 0 of 57 (0%) | 0 | 3 of 3 |
