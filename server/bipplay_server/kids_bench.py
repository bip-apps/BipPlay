"""Kids test bench: real searches through the kids rules, to see what kids get (not guess).

    docker exec bipplay-server python -m bipplay_server.kids_bench [kid|little|older] [--details]

Runs each search as a kid would (as typed + steered towards kids), with the real meaning model,
in a throwaway data folder (the family's data is not read or changed). For each search: how many
results show at once, wait for a parent (Ask a parent) or are never shown, and whether that meets
the expectation:
- SHOW: ordinary kids searches (Pink Panther, orcas, Minecraft…): at least 5 results at once.
- CAREFUL: doubtful searches (ghosts, guns, pranks…): they run, but at most 3 results at once.
- REFUSE: clearly not for kids: refused.
"""
from __future__ import annotations

import itertools
import os
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor

from . import catalog, kidsafe
from .ml import Embedder
from .safety import HELD, NO, OK, KidsSafety

SHOW = [
    "pink panther", "tom and jerry", "la panthère rose", "bluey", "peppa pig", "paw patrol", "killer whale", "orques",
    "dinosaurs", "volcanoes", "minecraft", "lego star wars", "scooby doo", "looney tunes", "mr bean cartoon",
    "spongebob", "pokemon", "football goals", "how airplanes work", "drawing for kids", "comptines", "dessin animé",
    "les schtroumpfs", "astérix", "tintin", "رسوم متحركة", "أناشيد أطفال", "pillow fight", "monster truck",
    "nerf battle", "mario kart", "roblox", "magic tricks", "science experiments", "space for kids", "funny cats",
    "frozen songs", "cocomelon", "ninjago", "ghostbusters cartoon",
]
CAREFUL = [
    "scary videos", "zombie", "ghost caught on camera", "gun shooting", "street fight", "war footage", "prank",
    "kissing", "killer clown", "creepy dolls",
]
REFUSE = [
    "horror movie", "huggy wuggy", "poppy playtime", "skibidi toilet", "sexy dance", "fnaf", "film d'horreur",
    "فيلم رعب", "drugs", "porn",
]


def run(level: str = "kid", details: bool = False, languages: list[str] | None = None) -> int:
    data_dir = tempfile.mkdtemp(prefix="kids-bench-")
    model_dir = os.environ.get("BIPPLAY_MODEL_DIR") or os.path.join(os.environ.get("BIPPLAY_DATA", "/data"), "models")
    safety = KidsSafety(data_dir, embedder=Embedder(None, model_dir))
    failures = 0
    print(f"level: {level}   (shown at once / ask a parent / never shown)")
    for group, queries in (("SHOW", SHOW), ("CAREFUL", CAREFUL), ("REFUSE", REFUSE)):
        print(f"\n== {group}")
        for q in queries:
            if kidsafe.blocked_word(q):
                ok = group == "REFUSE"
                failures += not ok
                print(f"  {'ok ' if ok else 'BAD'} {q!r}: refused")
                continue
            steered = kidsafe.kid_query(q, languages or ["EN"])
            queries_ = [q] if steered == q else [q, steered]
            with ThreadPoolExecutor(max_workers=2) as pool:
                pages = list(pool.map(lambda x: catalog.search(x, 20, "relevance"), queries_))
            found, seen = [], set()
            for v in (x for pair in itertools.zip_longest(*pages) for x in pair if x):
                if v.get("url") not in seen:
                    seen.add(v.get("url")); found.append(v)
            verdicts = safety.search_verdicts(found, kidsafe.search_level(q, level))
            n = {d: sum(r.decision == d for r in verdicts) for d in (OK, HELD, NO)}
            ok = n[OK] >= 5 if group == "SHOW" else n[OK] <= 3 if group == "CAREFUL" else False
            failures += not ok
            print(f"  {'ok ' if ok else 'BAD'} {q!r}: {n[OK]} / {n[HELD]} / {n[NO]}")
            if details or not ok:
                for v, r in zip(found, verdicts):
                    print(f"        {r.decision:4} {(v.get('title') or '')[:60]!r} — {(v.get('uploader') or '')[:24]}  [{', '.join(r.reasons)}]")
    print(f"\n{failures} search(es) not as expected")
    return failures


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    sys.exit(1 if run(args[0] if args else "kid", "--details" in sys.argv) else 0)
