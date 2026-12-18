#!/usr/bin/env python3
"""Draws the headline chart: each contender's decompression speed-up over snappy-java as shipped, per corpus.

Usage: chart.py results.json corpora-dir out.svg
Writes out.svg and, when rsvg-convert is on the PATH, out.png at twice the size. Stdlib only.
"""
import json, math, os, shutil, subprocess, sys

CORPORA = [("midjourney", "Parquet, INT64 column"), ("taxi", "Parquet, NYC taxi trips"),
           ("urls", "Snappy testdata: URLs"), ("html", "Snappy testdata: HTML"), ("geo", "Snappy testdata: protobuf")]
BARS = [("snappy-java-gcc", "#a5d8ff", "#1864ab", "GCC 16 rebuild"),
        ("snappy-java-clang", "#1971c2", "#1971c2", "clang 23 rebuild"),
        ("java-plain", "#fab005", "#e67700", "pure Java"),
        ("java-vector", "#f08c00", "#e67700", "pure Java + Vector API")]
BASELINE = "snappy-java"
# Three levels of spacing: bars of a pair < the native pair and the Java pair < corpora.
BAR_W, BAR_GAP, PAIR_GAP = 21, 3, 8
PLOT_L, PLOT_R, Y0, PLOT = 70, 740, 400.0, 300.0


def size(corpora, name):
    total = 0
    with open(os.path.join(corpora, name, "manifest.txt")) as f:
        for line in f:
            fields = line.split()
            if len(fields) >= 5:
                total += int(fields[4])
    return total


def main():
    results, corpora, out = sys.argv[1], sys.argv[2], sys.argv[3]
    score = {(r["params"]["corpus"], r["params"]["decompressor"]): r["primaryMetric"]["score"]
             for r in json.load(open(results))}
    missing = [(c, d) for c, _ in CORPORA for d in [BASELINE] + [b[0] for b in BARS] if (c, d) not in score]
    if missing:
        sys.exit("chart: no result for " + ", ".join("{}/{}".format(c, d) for c, d in missing))
    # Rounded to the one decimal the labels show, and drawn at that height, so that equal labels mean equal bars.
    factor = {(c, d): round(score[(c, d)] / score[(c, BASELINE)], 1) for c, _ in CORPORA for d, *_ in BARS}

    axis_max = math.ceil(max(factor.values()) * 1.08)
    scale = PLOT / axis_max
    grid, ticks = [], ['<text x="62" y="404">0</text>']
    for i in range(1, axis_max + 1):
        y = Y0 - i * scale
        grid.append('<line x1="70" y1="{0:.1f}" x2="740" y2="{0:.1f}"/>'.format(y))
        ticks.append('<text x="62" y="{:.1f}">{}×</text>'.format(y + 4, i))

    group_w = len(BARS) * BAR_W + (len(BARS) - 1) * BAR_GAP + PAIR_GAP
    gap = ((PLOT_R - PLOT_L - 16) - len(CORPORA) * group_w) / (len(CORPORA) - 1)
    left = PLOT_L + 8
    bars = []
    for corpus, what in CORPORA:
        for i, (d, fill, label_colour, _) in enumerate(BARS):
            f = factor[(corpus, d)]
            h = round(f * scale)
            x = left + i * (BAR_W + BAR_GAP) + (PAIR_GAP if i >= 2 else 0)
            bars.append('<rect x="{:.0f}" y="{:.0f}" width="{}" height="{}" rx="2" fill="{}"/>'.format(x, Y0 - h, BAR_W, h, fill))
            bars.append('<text x="{:.0f}" y="{:.0f}" font-size="10.5" font-weight="700" fill="{}" stroke="#ffffff" stroke-width="3" paint-order="stroke" text-anchor="middle">{:.1f}</text>'
                        .format(x + BAR_W / 2, Y0 - h - 6, label_colour, f))
        cx = left + group_w / 2
        gbs = score[(corpus, BASELINE)] * size(corpora, corpus) / 1e9
        bars.append('<text x="{:.0f}" y="420" font-size="12.5" font-weight="700" fill="#1a1a1a" text-anchor="middle">{}</text>'.format(cx, corpus))
        bars.append('<text x="{:.0f}" y="435" font-size="10.5" fill="#868e96" text-anchor="middle">{}</text>'.format(cx, what))
        bars.append('<text x="{:.0f}" y="450" font-size="10.5" fill="#868e96" text-anchor="middle">1× = {:.2f} GB/s</text>'.format(cx, gbs))
        left += group_w + gap

    one_y = Y0 - scale
    legend, lx = [], 40
    for _, fill, _, label in BARS:
        legend.append('<rect x="{}" y="82" width="12" height="12" rx="2" fill="{}"/>'.format(lx, fill))
        legend.append('<text x="{}" y="92" font-size="11.5" fill="#495057">{}</text>'.format(lx + 17, label))
        lx += 17 + int(len(label) * 7.2) + 16
    legend.append('<line x1="{0}" y1="88" x2="{1}" y2="88" stroke="#495057" stroke-width="1.6" stroke-dasharray="5 3"/>'.format(lx, lx + 26))
    legend.append('<text x="{}" y="92" font-size="11.5" fill="#495057">as shipped (1×)</text>'.format(lx + 31))

    svg = """<svg xmlns="http://www.w3.org/2000/svg" width="780" height="546" viewBox="0 0 780 546" font-family="-apple-system, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif">
  <rect width="780" height="546" fill="#ffffff"/>
  <text x="40" y="30" font-size="20" font-weight="700" fill="#1a1a1a">Snappy decompression on the JVM: snappy-java vs. current compilers</text>
  <text x="40" y="50" font-size="12.5" fill="#495057">Speed-up over snappy-java 1.1.10.12 as shipped, built with GCC 4.8.3 (higher is better)</text>
  <text x="40" y="67" font-size="11" fill="#868e96">AMD Ryzen 9 9950X · clock pinned at 4.3 GHz · single thread · Java 25 · heap arrays</text>
  {legend}
  <g transform="translate(0, 16)">
  <text x="22" y="250" font-size="12.5" fill="#495057" transform="rotate(-90 22 250)" text-anchor="middle">speed-up over snappy-java as shipped</text>
  <g stroke="#ececec" stroke-width="1">
    {grid}
  </g>
  <g font-size="11" fill="#adb5bd" text-anchor="end">
    {ticks}
  </g>
  <line x1="70" y1="400" x2="740" y2="400" stroke="#bbb" stroke-width="1.5"/>
  <line x1="70" y1="{one_y:.1f}" x2="740" y2="{one_y:.1f}" stroke="#495057" stroke-width="1.6" stroke-dasharray="5 3"/>
  {bars}
  <text x="44" y="502" font-size="11" fill="#868e96">Rebuilds: snappy-java's own sources, Makefile and flags; only the compiler differs.</text>
  <text x="44" y="518" font-size="11" fill="#868e96">Code and full results: github.com/gunnarmorling/snappy-java-decompress-bench</text>
  </g>
</svg>
""".format(legend="\n  ".join(legend), grid="\n    ".join(grid), ticks="\n    ".join(ticks), bars="\n  ".join(bars), one_y=one_y)
    with open(out, "w") as f:
        f.write(svg)
    print("wrote " + out)
    if shutil.which("rsvg-convert"):
        png = out[:-4] + ".png"
        subprocess.run(["rsvg-convert", "-z", "2", "-o", png, out], check=True)
        print("wrote " + png)


if __name__ == "__main__":
    main()
