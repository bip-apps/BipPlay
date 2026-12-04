"""Kids rules for the legal sources besides YouTube (NASA, Blender, Internet Archive, Wikimedia
Commons, PeerTube, podcasts; see docs/SOURCES.md).

The apps search those sources themselves and play from them directly. When the home server can be
reached, a kid's results (and each item before it plays) are checked here, so the server stays the
authority: the parents' blocks and approvals, the word rules (kidsafe) and the meaning model
(safety.KidsSafety) apply, together with what the app knows from the source (its trust, its own
sensitive / explicit flags, whether the item is in the source's kids pool).

The score is the same as the phone's (core/.../sources/KidsScore.kt; a test keeps the numbers
equal), plus the meaning model:

- little (3-6): approved first; anything else only with a very high score.
- kid (7-12): everything in the included sources; only clear risks hidden.
- older (13-17): everything except clearly unsafe; borderline gets a small note.

Results "near the line" (shown with a note, held, hidden for a weak reason) are counted in the
kid's search log for the weekly family report: titles only, never more than the report shows.
"""
from __future__ import annotations

import re
from typing import Any, Callable, Optional

from . import kidsafe

LEVELS = ("little", "kid", "older")
EXCLUDED_SOURCES = {"vimeo", "dailymotion", "odysee", "lbry", "rumble", "bitchute", "khanacademy",
                    "britishpathe", "nebula", "curiositystream"}
# OURS: the family's own videos (ours.py): trusted like a parent's approval, once the server checked it is one.
KNOWN_SOURCES = {"NASA", "BLENDER", "ARCHIVE", "COMMONS", "PEERTUBE", "PODCAST", "OURS", "youtube"}

LITTLE_SHOW = 85
LITTLE_HOLD = 60
KID_SHOW = 55
KID_HOLD = 35
OLDER_NOTE = 35
# The meaning model (when it runs): very sure it's not for kids = never; unsure = lower score.
P_STRONG = 0.08
P_WEAK = 0.35

SHOW, NOTE, HOLD, HIDE = "show", "note", "hold", "hide"


def _norm(s: Any) -> str:
    return str(s or "").strip().rstrip("/").casefold()


def _stricter(level: str) -> str:
    return "kid" if level == "older" else "little"


def search_level(query: str, level: str) -> str:
    """A doubtful search runs one level stricter (as kidsafe.search_level)."""
    return _stricter(level) if query and kidsafe.soft_word(query) else level


def clean_item(raw: Any) -> Optional[dict]:
    """One item as the app sends it, with only the fields used here, bounded."""
    if not isinstance(raw, dict):
        return None
    url = str(raw.get("url") or "")[:500]
    if not url.startswith("https://"):
        return None
    tags = raw.get("tags") if isinstance(raw.get("tags"), list) else []
    try:
        trust = max(0, min(100, int(raw.get("trust") or 0)))
    except (TypeError, ValueError):
        trust = 0
    level = raw.get("minLevel") if raw.get("minLevel") in LEVELS else None
    return {
        "url": url, "title": str(raw.get("title") or "")[:300], "uploader": str(raw.get("uploader") or "")[:200],
        "uploaderUrl": str(raw.get("uploaderUrl") or "")[:500], "description": str(raw.get("description") or "")[:1000],
        "tags": [str(t)[:60] for t in tags[:30]], "source": str(raw.get("source") or "")[:30], "trust": trust,
        "adult": bool(raw.get("adult")), "madeForKids": bool(raw.get("madeForKids")),
        "kidsPool": raw.get("kidsPool", True) is not False, "minLevel": level, "isLive": bool(raw.get("isLive")),
    }


def assess(item: dict, level: str, *, blocked: bool = False, approved: bool = False, p: Optional[float] = None,
           topics: list[str] | None = None, family: bool = False) -> tuple[str, int, list[str], bool, Optional[str]]:
    """(decision, score, reasons, strong, note) for one source item and one kid. [family]: the server checked
    that it is one of the family's own videos ("Our videos", in the kids set): a trusted family source."""
    level = level if level in LEVELS else "kid"
    if blocked:
        return HIDE, 0, ["a parent blocked it"], True, None
    if item["source"] == "OURS":
        if not family:       # claims to be a family video but isn't one the server knows: never
            return HIDE, 0, ["not one of the family's videos"], True, None
        hard = kidsafe.word_risk(item)[0]
        if hard:
            return HIDE, 0, [f"word: {hard}"], True, None
        return SHOW, 100, ["the family's own video"], False, None
    if item["source"].casefold() in EXCLUDED_SOURCES:
        return HIDE, 0, ["excluded source"], True, None
    if item["adult"]:
        return HIDE, 0, ["marked adult by the source"], True, None
    hard, soft = kidsafe.word_risk(item)
    if approved:
        if hard:
            return HIDE, 0, [f"word: {hard}"], True, None
        return SHOW, 100, ["a parent approved it"], False, None
    if hard:
        return HIDE, 0, [f"word: {hard}"], True, None
    if p is not None and p < P_STRONG:
        return HIDE, 0, [f"meaning {p:.2f}"], True, None
    if not item["kidsPool"]:
        return HIDE, 10, ["not in this source's kids pool"], False, None
    if item["minLevel"] and LEVELS.index(level) < LEVELS.index(item["minLevel"]):
        return HIDE, 30, [f"for {item['minLevel']} kids and up"], False, None

    score = item["trust"]
    reasons = [f"trust {score}"]
    if soft:
        score -= 35
        reasons.append(f"word: {soft}")
    desc = item.get("description") or ""
    if desc:
        dh = kidsafe.blocked_word(desc)
        ds = None if dh else kidsafe.soft_word(desc)
        if dh:
            score -= 40
            reasons.append(f"description: {dh}")
        elif ds:
            score -= 10
            reasons.append(f"description: {ds}")
    visible = kidsafe.visible_text(item)
    if kidsafe.has_kid_signal(visible):
        score += 15
        reasons.append("kid signal")
    if item["madeForKids"]:
        score += 20
        reasons.append("made for kids (source)")
    text = kidsafe.normalize(visible)
    if any(len(t) >= 3 and kidsafe.normalize(t) in text for t in (topics or []) if kidsafe.normalize(t).strip()):
        score += 10
        reasons.append("close to what the family approved")
    if item["isLive"]:
        score -= 15
        reasons.append("live")
    if p is not None and p < P_WEAK:
        score -= 20
        reasons.append(f"meaning {p:.2f}")
    score = max(0, min(100, score))

    if level == "little":
        if score >= LITTLE_SHOW and not soft:
            return SHOW, score, reasons, False, None
        return (HOLD if score >= LITTLE_HOLD else HIDE), score, reasons, False, None
    if level == "kid":
        if score >= KID_SHOW and not soft:
            return SHOW, score, reasons, False, None
        return (HOLD if score >= KID_HOLD else HIDE), score, reasons, False, None
    if soft or score < OLDER_NOTE:
        return NOTE, score, reasons, False, (f"May include: {soft}" if soft else "Not checked by a parent yet")
    return SHOW, score, reasons, False, None


def near_line(decision: str, strong: bool, score: int) -> bool:
    return decision in (NOTE, HOLD) or (decision == HIDE and not strong and score >= 20)


def check_items(profile: dict, level: str, query: str, items: list[dict], *,
                blocked: Callable[[dict], bool], approved: Callable[[dict], bool],
                p_safe: Callable[[list[str]], Any] | None = None, topics: list[str] | None = None,
                family: Callable[[dict], bool] | None = None) -> list[dict]:
    """Verdicts for a kid's source items ([] for grown-ups: nothing to check)."""
    if profile.get("kind") != "kid":
        return [{"url": it["url"], "decision": SHOW} for it in items]
    level = search_level(query, level)
    ps = None
    if p_safe is not None and items:
        try:
            ps = p_safe([f"{it['title']} — {it['uploader']}" for it in items])
        except Exception:
            ps = None
    out = []
    for i, it in enumerate(items):
        p = None if ps is None else float(ps[i])
        ours = it["source"] == "OURS" and family is not None and family(it)
        d, score, reasons, strong, note = assess(it, level, blocked=blocked(it), approved=approved(it), p=p, topics=topics,
                                                 family=ours)
        out.append({"url": it["url"], "decision": d, "score": score, "reasons": reasons, "strong": strong,
                    "near": near_line(d, strong, score), **({"note": note} if note else {})})
    return cap_doubtful(query, out)


def cap_doubtful(query: str, verdicts: list[dict]) -> list[dict]:
    """As safety.cap_doubtful: a doubtful search shows at most DOUBTFUL_SHOWN items at once (highest score
    first; what a parent approved isn't counted); the rest are hidden quietly."""
    from .safety import DOUBTFUL_SHOWN
    if not (query and kidsafe.soft_word(query)):
        return verdicts
    shown = [i for i, v in enumerate(verdicts)
             if v["decision"] in (SHOW, NOTE) and "a parent approved it" not in v.get("reasons", [])]
    keep = set(sorted(shown, key=lambda i: (-verdicts[i].get("score", 0), i))[:DOUBTFUL_SHOWN])
    return [{**v, "decision": HIDE, "reasons": v.get("reasons", []) + [f"doubtful search: only {DOUBTFUL_SHOWN} at once"],
             "near": False} if i in shown and i not in keep else v for i, v in enumerate(verdicts)]


_TITLE = re.compile(r"\s+")


def near_titles(items: list[dict], verdicts: list[dict], n: int = 3) -> list[str]:
    """Up to n titles near the line, for the weekly report."""
    by_url = {it["url"]: it for it in items}
    out = []
    for v in verdicts:
        if v.get("near"):
            title = _TITLE.sub(" ", by_url.get(v["url"], {}).get("title") or "").strip()[:120]
            if title and title not in out:
                out.append(title)
        if len(out) >= n:
            break
    return out
