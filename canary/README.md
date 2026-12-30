# The canary person

On every push an invented customer walks through the whole shop, is forgotten, and is then searched for in the raw
files of every database.

```
./mvnw package        # once
canary/run.sh all     # needs Docker; a few minutes
```

| File | What |
|---|---|
| canary.py | the walk, the erasure and the search |
| privacy-map.json | every table and column: personal, linked to a person, or harmless; and what forgets it |
| check_map.py | is the map complete? |
| run.sh | the same on your computer and on GitHub |
| test_canary.py | tests for the testers |

**You added a table or a column?** The check fails until you describe it in `privacy-map.json`. If it is about people,
name the store that forgets it, or say why it is kept. Calling it "harmless" when it isn't doesn't help: the canary
turns up in it.
