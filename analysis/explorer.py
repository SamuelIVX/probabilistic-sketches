"""Build a standalone measured memory comparison with no third-party dependencies."""
import csv
from html import escape
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "docs/results/memory.csv"
FAMILIES = {
    "hll": ("Distinct counts", "HyperLogLog"),
    "cuckoo": ("Membership", "Cuckoo"),
    "bloom": ("Membership", "Bloom"),
    "counting_bloom": ("Membership", "Counting Bloom"),
    "cms": ("Frequency", "Count-Min"),
    "tdigest": ("Quantiles", "t-digest"),
}


def build(rows):
    options, panels, baselines, seen = {}, [], {}, set()
    counts = set()
    for row in rows:
        kind, config = row["sketch"], (row["config"] or "").strip()
        if kind not in FAMILIES or not config or (kind, config) in seen or None in row:
            raise ValueError("Unknown, incomplete or duplicate configuration")
        seen.add((kind, config))
        group, label = FAMILIES[kind]
        items, payload, retained, exact = (int(row[k]) for k in
            ("items", "sketch_size_bytes", "sketch_retained_bytes", "exact_retained_bytes"))
        counts.add(items)
        oracle = "set" if group in ("Membership", "Distinct counts") else group
        if (items <= 0 or not 0 < payload <= retained or exact <= 0
                or baselines.setdefault(oracle, exact) != exact):
            raise ValueError("Inconsistent memory measurements")
        options.setdefault(group, []).append(
            f'<option value="{len(panels)}">{label} · {escape(config)}</option>')
        scale = max(retained, exact)
        hidden = " hidden" if panels else ""
        panels.append(f"""<section{hidden}>
          <h2>{retained / exact:.3%}</h2>
          of the exact baseline’s retained memory
          <p>{label} <b>{retained:,} B</b></p>
          <div class="rail"><div style="width:{retained / scale:.6%}"></div></div>
          <p>Exact baseline <b>{exact:,} B</b></p>
          <div class="rail"><div class="exact" style="width:{exact / scale:.6%}"></div></div>
          <p>Sketch payload <b>{payload:,} B</b></p>
        </section>""")
    if len(counts) != 1 or {kind for kind, _ in seen} != set(FAMILIES):
        raise ValueError("Expected all sketch families at one item count")
    groups = "".join(f'<optgroup label="{name}">{"".join(values)}</optgroup>'
                     for name, values in options.items())
    template = Path(__file__).with_name("explorer.html").read_text(encoding="utf-8")
    return template.format(items=counts.pop(), groups=groups, panels="".join(panels))


if __name__ == "__main__":
    output = ROOT / "build/memory.html"
    with SOURCE.open(newline="", encoding="utf-8") as source:
        page = build(csv.DictReader(source))
    output.parent.mkdir(exist_ok=True)
    output.write_text(page, encoding="utf-8")
    print(output.as_uri())
