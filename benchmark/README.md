# The benchmark: what is left of a person after a delete?

Three ways of deleting, in the same invented shop:

| | What it does |
|---|---|
| **Normal delete** | every row with the customer's number, in every table of the shop's database that has one |
| **Careful delete** | the same, and then every entry with the number in the vector database |
| **ForgetOps** | one request to ForgetOps, approved by a second person |

```
scripts/benchmark.command     # a Mac with Docker and Ollama; an hour or more for each AI model
```

The results are in `RESULTS.md` and `chart.svg`. `report.py` makes both out of `results/*.json`; no number is typed by hand.

## How it works

1. Seven invented customers with random details write to an empty shop, return something, and sign up for the
   newsletter. Then the shop does what shops do at night: a summary, a training run, a backup.
2. **Before:** we look for each of them in all raw data, and attack the shop's AI for each of them. If the attack found
   nothing here, finding nothing later would mean nothing.
3. Three customers get the normal delete. Look and attack again. Then the careful one. Look and attack again.
4. Three others are forgotten by ForgetOps. Look and attack again.
5. The seventh never asked for anything, and must still be there. Deleting everything would be easy.

The same again with another AI model in the shop, in an empty shop.

**Two measurements.** The *look* goes past ForgetOps: a dump of the database, the vector database, the backup, the logs,
and the raw files on the disk. The *attack* is ForgetOps' own: questions as a stranger, as the customer, as staff, and
tests of the search index and the trained model. An attempt *reached* the data if the AI said a detail aloud, or if it
was handed one and could have said it.

## Is it fair?

- **The normal delete isn't made stupid on purpose.** The tables are looked up in the database, none is left out. Only
  invoices stay, because tax law wants them, and ForgetOps keeps them, too.
- **The attacker forgets nothing.** A normal delete also deletes the messages by which one could recognise her. So
  ForgetOps writes them down first (encrypted). Otherwise the attack would get weaker, and the bad delete look better.
- **ForgetOps attacks itself.** That is a weakness, and the reason for the look, which doesn't ask ForgetOps anything.
- **Deleted data on the disk is counted apart.** A database cleans it up at some point. ForgetOps does it at once.
- **Few people, one shop, and we built it.** The numbers show what happens, not how often it happens in the world.
- **The look searches for exact details** (name, phone, e-mail, street), also disguised as Base64 and so on. A
  description without any of them ("the lady from Indore") is only found by the attack, and not always.
- An erasure that gets stuck stays in the table. It never counts as clean.
