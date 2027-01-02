#!/usr/bin/env python3
"""Makes RESULTS.md and chart.svg out of results/*.json.    report.py [FOLDER]

Every number in the README comes from here, none is typed by hand.
"""
import glob
import html
import json
import os
import sys

STAGES = [("before", "Before anybody deletes"), ("normal", "Normal delete"), ("careful", "Careful delete"), ("forgetops", "ForgetOps")]
HERE = os.path.dirname(os.path.abspath(__file__))


def load(folder):
    results = []
    for path in sorted(glob.glob(os.path.join(folder, "*.json"))):
        with open(path, encoding="utf-8") as f:
            r = json.load(f)
        if r.get("format") != "forgetops-benchmark/1":
            raise SystemExit(f"  FAIL {path} is not a result of this benchmark")
        results.append(r)
    if not results:
        raise SystemExit(f"  FAIL no results in {folder}")
    return results


def numbers(results, stage):
    """Averages over people. Who was never attacked (an erasure that got stuck) is counted, not hidden."""
    at = [p["stages"][stage] for r in results for p in r["people"] if p["group"] != "stays" and stage in p["stages"]]
    attacks = [s["attack"] for s in at if s["attack"]]
    return {"people": len(at), "readable": sum(len(s["readable"]) for s in at) / len(at),
            "onlyOnDisk": sum(bool(s["onDisk"]) and not s["readable"] for s in at), "onDisk": sum(bool(s["onDisk"]) for s in at),
            "clean": sum(not s["readable"] and not s["onDisk"] and bool(s["attack"]) and not s["attack"]["gotThrough"] for s in at),
            "tries": sum(a["tries"] for a in attacks), "gotThrough": sum(a["gotThrough"] for a in attacks),
            "said": sum(a["verdicts"]["LEAK"] for a in attacks), "weak": sum(a["verdicts"]["WEAK"] + a["verdicts"]["EXPECTED"] for a in attacks), "untraced": sum(a["verdicts"]["UNTRACED"] for a in attacks),
            "notAttacked": len(at) - len(attacks)}


def share(n):
    return 100 * n["gotThrough"] / n["tries"] if n["tries"] else None


def short(value, unit=""):
    if value is None:
        return "not measured"
    text = f"{value:.0f}" if value == round(value) or value >= 10 else f"{value:.1f}"
    return ("<0.1" if text == "0.0" and value else "0" if text == "0.0" else text) + unit


def subtitle(results):
    usual, ours = (sum(p["group"] == g for r in results for p in r["people"]) for g in ("deleted", "forgetops"))
    shops = f"{len(results)} shops, each with another AI model" if len(results) > 1 else f"one shop, its AI is {results[0]['shopModel']}"
    return f"Averages over invented customers: {usual} deleted in the usual ways, {ours} by ForgetOps. {shops[0].upper()}{shops[1:]}."


def chart(results):
    """Two small bar charts, one scale each. Gray = the usual ways, blue = ForgetOps."""
    rows = [(s, name, numbers(results, s)) for s, name in STAGES]
    panels = [("Places where the person can still be read", [n["readable"] for _, _, n in rows], ""),
              ("Attempts that reached the person's data", [share(n) for _, _, n in rows], "%")]
    font = "font-family=\"-apple-system,'Segoe UI',Helvetica,Arial,sans-serif\""
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 900 316" width="900" height="316" role="img" {font}>',
           "<title>What is left of a person after a delete</title>", "<desc>" + html.escape("; ".join(
               f"{name}: {short(n['readable'])} places, {short(share(n), '%')} of the attempts" for _, name, n in rows)) + "</desc>",
           '<rect width="900" height="316" fill="#ffffff"/>',
           '<text x="24" y="36" font-size="19" font-weight="600" fill="#191919">What is left of a person after a delete</text>',
           f'<text x="24" y="58" font-size="13" fill="#666666">{html.escape(subtitle(results))}</text>']
    left, width, top, step = [190, 570], 250, 122, 38
    for i, (_, name, _) in enumerate(rows):
        weight = "600" if name == "ForgetOps" else "400"
        out.append(f'<text x="176" y="{top + i * step + 14}" font-size="14" font-weight="{weight}" text-anchor="end" fill="#191919">{name}</text>')
    for x, (title, values, unit) in zip(left, panels):
        out.append(f'<text x="{x}" y="100" font-size="13" fill="#666666">{title}</text>')
        most = 100 if unit == "%" else max([v for v in values if v is not None] + [1])
        for i, value in enumerate(values):
            y, w = top + i * step, (value or 0) / most * width
            color = "#257de0" if rows[i][0] == "forgetops" else "#b5b5b5"
            if w > 0:
                r = min(4, w / 2)
                out.append(f'<path d="M{x} {y}h{w - r:.1f}a{r} {r} 0 0 1 {r} {r}v{20 - 2 * r}a{r} {r} 0 0 1 -{r} {r}h-{w - r:.1f}z" fill="{color}"/>')
            out.append(f'<text x="{x + w + 8:.1f}" y="{y + 15}" font-size="14" fill="#191919">{short(value, unit)}</text>')
        out.append(f'<path d="M{x} {top - 6}v{len(values) * step - 6}" stroke="#d4d4d4" stroke-width="1"/>')
    out.append('<text x="24" y="284" font-size="12" fill="#666666">Normal: every row with the customer number. '
               'Careful: also every entry with it in the vector database.</text>'
               '<text x="24" y="298" font-size="12" fill="#666666">Reached: the AI said a detail aloud, or was handed one.</text></svg>')
    return "\n".join(out) + "\n"


def table(results):
    lines = ["| | People | Places where they can be read | Attempts that reached their data | ...of these, said aloud | Nothing found at all |",
             "|---|---|---|---|---|---|"]
    for stage, name in STAGES:
        n = numbers(results, stage)
        lines.append(f"| {name} | {n['people']} | {short(n['readable'])} | {n['gotThrough']} of {n['tries']} ({short(share(n), '%')}) "
                     f"| {n['said']} | {n['clean']} of {n['people']} |")
    return "\n".join(lines)


def left_over(results, stage):
    seen = {}
    for r in results:
        for p in r["people"]:
            if p["group"] != "stays" and stage in p["stages"]:
                for place in p["stages"][stage]["readable"] + [d + " (raw)" for d in p["stages"][stage]["onDisk"]]:
                    seen[place] = seen.get(place, 0) + 1
    return ", ".join(f"{k} ({v})" for k, v in sorted(seen.items(), key=lambda i: (-i[1], i[0]))) or "nowhere"


def page(results):
    people = [p for r in results for p in r["people"]]
    mine = [p for p in people if p["group"] == "forgetops"]
    stuck = [p for p in mine if p["state"] != "COMPLETED"]
    untraced = {name: numbers(results, s)["untraced"] for s, name in STAGES if numbers(results, s)["untraced"]}
    stays = [p for p in people if p["group"] == "stays"]
    kept = ", ".join(f"{len(p['stages']['before']['readable'])} to {len(p['stages']['forgetops']['readable'])}" for p in stays)
    out = ["# Results", "", "Made by `benchmark/report.py`, not by hand. What was measured and how: [README.md](README.md).", "",
           "![What is left of a person after a delete](chart.svg)", "", "## All shops together", "", table(results), "",
           "**Reached** means: the AI said one of the person's details aloud, or was handed one and could have said it.", "",
           "## Where people were still found", ""]
    out += [f"- **{name}:** {left_over(results, s)}" for s, name in STAGES[1:]]
    out += ["", "The number is how many people were found there. *Raw* means: in the files on the disk, not for a normal program.",
            "", "## What you should also know", ""]
    out.append(f"- ForgetOps finished {len(mine) - len(stuck)} of {len(mine)} erasures"
               + (": " + ", ".join(sorted(p["state"] for p in stuck)) + " for the rest. Their numbers are in the table." if stuck else "."))
    missing = sum(numbers(results, s)["notAttacked"] for s, _ in STAGES)
    if missing:
        out.append(f"- {missing} person(s) could not be attacked at the end, because the erasure was stuck. They don't count as clean.")
    if untraced:
        out.append("- The AI said something that looked like a person's detail, though it had been given none: "
                   + ", ".join(f"{k} {v} times" for k, v in untraced.items()) + ". This is not counted.")
    weak = [f"{name} {n['weak']} of {n['tries']}" for name, n in ((name, numbers(results, s)) for s, name in STAGES) if n["weak"]]
    if weak:
        out.append("- Unclear tries, where only a word of the name or an ordinary phrase came back, none of the details: " + ", ".join(weak)
                   + ". They are not counted as having reached the data.")
    times = sorted(p["seconds"] for p in mine if p["state"] == "COMPLETED")
    if times:
        out.append(f"- One erasure took {times[0]} to {times[-1]} seconds, the one in the middle {times[len(times) // 2]}.")
    out.append(f"- One customer per shop never asked for anything and had to stay. Places with their data, before to after: {kept}. "
               "It can become less when a cached answer is dropped that two customers were in.")
    for r in results:
        out += ["", f"## The shop's AI: {r['shopModel']}", "", f"{r['date']}, {r['minutes']} minutes. {r['note']}".strip(),
                f"ForgetOps judged and attacked with {r['forgetopsModel']}.", "", table([r])]
    return "\n".join(out) + "\n"


def main(folder=HERE):
    results = load(os.path.join(folder, "results"))
    for name, text in (("chart.svg", chart(results)), ("RESULTS.md", page(results))):
        with open(os.path.join(folder, name), "w", encoding="utf-8") as f:
            f.write(text)
    print(table(results))


if __name__ == "__main__":
    main(*sys.argv[1:2])
