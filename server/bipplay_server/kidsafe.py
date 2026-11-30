"""Kids search: the word rules (what a kid may search for, which titles are a risk).

The idea (owner, 2026-11-25): **safe for kids, but not forbidding everything.** A video is held
back for a real reason, never because it doesn't *look* made for kids (Pink Panther, Tom & Jerry,
orca documentaries are fine). So words come in two strengths:

- **HARD**: clearly not for kids (adult, drugs, gore, horror games…). A search with one is
  refused (and tells a parent); a video with one in its title is never shown.
- **SOFT**: often harmless (kill → killer whale, fight → pillow fight, ghost → Casper). A search
  with one still runs; a video with one in its title waits for a parent ("Ask a parent").

Known harmless phrases ("killer whale", "nerf gun", "bikini bottom"…) are removed before
matching. Only titles, channel names and tags are checked: descriptions are full of noise
("fights", "for kids and adults", links…). Words are compared without accents, case or simple
letter tricks ("s3xy", "k!ll").
"""
from __future__ import annotations

import re
import unicodedata
from typing import Any, Iterable

# Never for kids. English, French, Arabic.
HARD = [
    # adult
    "sex", "sexy", "porn", "porno", "nude", "nudes", "naked", "nsfw", "xxx", "boobs", "lingerie", "hentai",
    "onlyfans", "stripper", "strip tease", "striptease", "erotic", "erotique", "seins", "toute nue", "18+",
    "twerk", "twerking", "kiss scene", "hot girls", "sensual", "sexe",
    "جنس", "سكس", "عاري", "اباحي", "إباحي",
    # gore, cruelty
    "gore", "suicide", "dead body", "execution", "torture", "beheading", "terrorist", "massacre",
    # horror (and the horror games kids get pulled into)
    "horror", "horreur", "jumpscare", "jump scare", "3am", "3 am challenge", "exorcism", "possessed", "creepypasta",
    "momo", "huggy wuggy", "poppy playtime", "siren head", "cartoon cat", "skinwalker", "slenderman",
    "five nights at freddy", "fnaf", ".exe", "skibidi",
    "رعب", "مرعب",
    # drugs, alcohol, gambling
    "drugs", "drug", "weed", "cocaine", "alcohol", "vodka", "drunk", "smoking", "vape", "casino", "gambling",
    "drogue", "cannabis", "alcool", "ivre", "fumer",
    "مخدرات", "خمر", "كحول",
    # bad words
    "fuck", "shit", "bitch", "dick", "pussy", "merde", "putain", "salope", "connard", "pute", "nique",
    # dangerous
    "blackout challenge", "tide pod", "challenge gone wrong", "dangerous challenge",
    # violence against people (owner, 2026-11-25: "kill people" ran as a doubtful search)
    "kill people", "killing people", "kills people", "kill someone", "kill somebody", "how to kill", "murder people",
    "kill yourself", "kys", "shooting people", "shoot people", "school shooting", "mass shooting", "people dying",
    "real death", "hurt people", "beat someone up",
    "tuer des gens", "tuer quelqu un", "comment tuer", "tue toi", "fusillade",
    "قتل الناس", "كيف تقتل",
]

# Often harmless, sometimes not: never refuses a search; a title with one waits for a parent.
SOFT = [
    "kill", "kills", "killing", "killer", "murder", "blood", "bloody", "gun", "guns", "shooting", "shoot", "weapon",
    "weapons", "war", "fight", "fights", "beating", "knife", "bomb", "scary", "creepy", "ghost", "ghosts",
    "demon", "zombie", "zombies", "haunted", "monster attack", "prank", "pranks", "kissing", "kiss", "bikini",
    "adult", "adults", "beer", "ass", "injection", "pregnant", "nightmare",
    "scarier", "scariest", "scared", "terrifying", "terrified", "spine chilling", "paranormal", "cursed", "creature",
    "kisses", "kissed", "combat", "fighter", "fighters", "fighting", "knockout", "knockouts", "military", "army",
    "sniper", "rifle", "pistol", "shooter", "graphic", "brutal", "violent", "violence", "killed", "dies", "death",
    "dead", "eat children",
    "tuer", "meurtre", "sang", "arme", "armes", "fusil", "guerre", "bagarre", "couteau", "bombe", "effrayant",
    "peur", "fantome", "demon", "hante", "adulte", "biere", "baiser", "enceinte",
    "قتل", "دم", "سلاح", "حرب", "جن", "شيطان",
]

# Harmless phrases that contain a listed word: removed before matching.
SAFE_PHRASES = [
    "killer whale", "killer whales", "orca killer whale", "killer bee", "killer bees", "pillow fight",
    "snowball fight", "food fight", "water fight", "water gun", "nerf gun", "nerf guns", "nerf war", "glue gun",
    "shooting star", "shooting stars", "photo shoot", "star wars", "friendly ghost", "plants vs zombies",
    "cookie monster", "monster truck", "monster trucks", "monster jam", "monsters inc", "bikini bottom",
    "blood cells", "blood cell", "pokemon battle", "tug of war", "war of the worlds lego",
    "for kids and adults", "kids and adults", "adults and kids", "pour petits et grands",
    "bataille de boules de neige", "bataille d oreillers", "etoile filante", "orque epaulard",
]

# Signs that a video is made for kids (they make it *more* likely to pass, never required).
KID_SIGNALS = [
    "kids", "kid", "children", "child", "toddler", "toddlers", "baby", "babies", "preschool", "kindergarten",
    "nursery", "nursery rhymes", "lullaby", "for kids", "learn", "learning", "educational", "abc", "alphabet",
    "phonics", "counting", "numbers", "colors", "colours", "shapes", "cartoon", "cartoons", "animation", "animated",
    "story", "stories", "storytime", "bedtime", "fairy tale", "songs for", "sing along", "craft", "crafts", "lego",
    "toys", "puzzle", "science for", "experiments", "dinosaur", "dinosaurs", "animals", "family friendly",
    "enfants", "enfant", "pour enfants", "maternelle", "comptine", "comptines", "dessin anime", "dessins animes",
    "apprendre", "histoire pour", "conte", "contes", "berceuse", "jouets",
    "اطفال", "أطفال", "للاطفال", "للأطفال", "كرتون", "رسوم متحركة", "اناشيد", "أناشيد", "تعليم",
    "arrac", "igerdan",
]

# Kept for older callers: everything that refuses a search / keeps a video out.
BLOCKED = HARD
UNSAFE_IN_VIDEO = HARD + SOFT

_SUFFIX = {"FR": "pour enfants", "AR": "للأطفال", "KAB": "i yigerdan", "EN": "for kids"}
_LEET = str.maketrans({"0": "o", "1": "i", "3": "e", "4": "a", "5": "s", "7": "t", "@": "a", "$": "s", "!": "i"})


def normalize(text: str) -> str:
    """Lower case, no accents, simple letter tricks undone, punctuation turned into spaces."""
    t = unicodedata.normalize("NFKD", (text or "").casefold())
    t = "".join(c for c in t if not unicodedata.combining(c))
    t = t.translate(_LEET)
    t = re.sub(r"[^\w+]+", " ", t)          # keep letters/digits (any script) and "+" (18+)
    return " " + re.sub(r"\s+", " ", t).strip() + " "


def _compile(words: Iterable[str]) -> list[str]:
    return sorted({normalize(w) for w in words if normalize(w).strip()}, key=len, reverse=True)


_HARD = _compile(HARD)
_SOFT = _compile(SOFT)
_SAFE = _compile(SAFE_PHRASES)
_SIGNALS = _compile(KID_SIGNALS)
_BLOCKED = _HARD
_UNSAFE = _compile(UNSAFE_IN_VIDEO)


def _without_safe_phrases(t: str) -> str:
    for p in _SAFE:
        t = t.replace(p, " ")
    return t


def _hit(text: str, words: list[str]) -> str | None:
    """The first listed word or phrase found as whole words in the text (harmless phrases ignored)."""
    t = _without_safe_phrases(normalize(text))
    # "s e x": runs of single letters are joined back into a word.
    tokens, out, run = t.split(), [], ""
    for tok in tokens:
        if len(tok) == 1:
            run += tok
        else:
            if run: out.append(run); run = ""
            out.append(tok)
    if run: out.append(run)
    joined = " " + " ".join(out) + " "
    for w in words:
        if w in t or w in joined:
            return w.strip()
    return None


def blocked_word(query: str) -> str | None:
    """Why a kid's search is refused (a HARD word found), or None. SOFT words don't refuse."""
    return _hit(query, _HARD)


def soft_word(text: str) -> str | None:
    return _hit(text, _SOFT)


def search_level(query: str, level: str) -> str:
    """A doubtful search ("war footage", "scary videos") runs, but its results get the next
    stricter level: the kid gets the kids' side of it, not the real thing."""
    if not _hit(query, _SOFT):
        return level
    return {"older": "kid"}.get(level, "little")


def has_kid_signal(text: str) -> bool:
    return _hit(text, _SIGNALS) is not None


def kid_query(query: str, languages: list[str] | None) -> str:
    """The query steered towards kids content in the kid's language ("volcans pour enfants")."""
    if _hit(query, _SIGNALS):
        return query
    lang = next((l for l in (languages or []) if l in _SUFFIX), "EN")
    return f"{query} {_SUFFIX[lang]}"


def visible_text(v: dict[str, Any]) -> str:
    """What a kid sees of a video: title, channel name, tags (never the description)."""
    return " ".join([v.get("title") or "", v.get("uploader") or "", " ".join(v.get("tags") or [])])


def word_risk(v: dict[str, Any]) -> tuple[str | None, str | None]:
    """(hard word, soft word) found in what a kid sees of a video."""
    text = visible_text(v)
    return _hit(text, _HARD), _hit(text, _SOFT)


def looks_kid_safe(title: str, uploader: str = "", description: str = "", tags: list[str] | None = None) -> bool:
    """No risky word in what a kid sees (the description is not checked: too noisy)."""
    hard, soft = word_risk({"title": title, "uploader": uploader, "tags": tags or []})
    return hard is None and soft is None


def video_ok_for_kid(data: dict[str, Any]) -> bool:
    """Full details of a video (before playing it): no age limit, not live, no risky word."""
    if int(data.get("ageLimit") or 0) > 0 or data.get("isLive"):
        return False
    return looks_kid_safe(data.get("title", ""), data.get("uploader", ""), tags=data.get("tags"))
