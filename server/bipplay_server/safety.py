"""Kids safety that learns: safe for kids, without forbidding everything.

A video from a channel nobody approved is judged on **real risk**, never on whether it *looks*
made for kids (owner, 2026-11-25: Pink Panther was hidden because its titles don't say "for kids").

- **Strong reasons** (never shown, and count against the channel): an age limit, a HARD word in
  the title, the meaning model very sure it's not for kids, a thumbnail very clearly unsafe, a
  parent's "Not OK".
- **Weak reasons** (the video waits for a parent: "Ask a parent"): a SOFT word ("killer",
  "ghost"…), the meaning model unsure, a doubtful thumbnail, a live stream, a channel that
  failed a strong check recently.
- **Strictness per kid** (parent's choice, or from the age): *little* (≈3-6) also wants a sign
  that it's made for kids; *kid* (≈7-12, default) shows everything without a reason to doubt;
  *older* (13+) waits for a parent only when two weak reasons add up.
- **Ask a parent**: a held-back video can be requested; the parent allows it (this video or the
  whole channel) or says no, and the model learns from both answers.

Parts:
1. **Meaning model.** Each title becomes a meaning vector with the multilingual model BipPlay
   already runs (MiniLM, ml.Embedder); a tiny logistic regression says how kid-safe it is.
   It learns from built-in examples (including ordinary harmless videos: cartoons, sport,
   cooking…), what the kids watched, refused searches, parents' answers and blocks.
2. **Thumbnail check (CLIP)** before a video from an unknown channel plays. Noisy on its own, so
   it decides only when very sure.
3. **Parents' "Not OK"** for a video or a whole channel.
4. **Channel trust.** Only a strong reason counts against a channel, and one failed video never
   holds back a whole channel (owner, 2026-11-30: one Pink Panther thumbnail held the whole official
   channel for 30 days). A channel waits for a parent only after 2 strong failures within 30 days
   that are also at least 1 in 4 of its checks; doubt never counts.

Every part degrades gracefully: without the models, the word rules (kidsafe) still apply.
"""
from __future__ import annotations

import io
import logging
import threading
import time
import urllib.request
from collections import OrderedDict
from typing import Any, Callable, Optional

import numpy as np

from . import kidsafe
from .recommend import JsonFile

log = logging.getLogger("bipplay.safety")

# Built-in examples, so the model works on day one (the family's own examples are added over time).
# "Safe" means fine for a child to watch, not only made for children.
SEED_SAFE = [
    "Learn colors with toy cars for toddlers", "Dinosaur facts for kids", "Peppa Pig full episodes",
    "Nursery rhymes and kids songs", "How volcanoes work, science for children", "Lego city building ideas",
    "Bedtime story for kids", "Learn to draw a cute cat", "Counting 1 to 20 for preschool", "Animals of the farm",
    "Space and planets for kids", "Easy science experiments at home", "Bluey best moments", "Origami for beginners",
    "Minecraft building a treehouse", "Funny animals compilation for kids", "Cartoon about friendship",
    "Apprendre les couleurs en français", "Comptines pour enfants", "Dessin animé pour enfants", "Les dinosaures expliqués aux enfants",
    "Histoire du soir pour enfants", "Expériences scientifiques faciles", "Apprendre l'alphabet", "Les animaux de la ferme",
    "أناشيد أطفال", "تعليم الحروف العربية للأطفال", "رسوم متحركة للأطفال", "قصص أطفال قبل النوم", "تعليم الألوان",
    "Paw Patrol rescue mission", "Sesame Street learning", "Math games for kids", "Kids yoga", "Magic tricks for kids",
    # ordinary harmless videos (classic cartoons, sport, nature, hobbies)
    "Pink Panther episode compilation", "The Pink Panther Show full episode", "Tom and Jerry classic cartoon compilation",
    "Looney Tunes Bugs Bunny best moments", "Scooby-Doo full episode marathon", "Mr Bean animated series",
    "Garfield and friends episode", "The Smurfs full episode", "Woody Woodpecker classic", "Popeye the sailor man",
    "Astérix et Obélix dessin animé", "Les Schtroumpfs épisode complet", "La Panthère Rose compilation",
    "Football best goals of the season", "Messi amazing skills", "Basketball highlights", "Olympic gymnastics final",
    "How airplanes fly", "Amazing facts about the ocean", "Orca whales hunting in the wild documentary",
    "Easy chocolate cake recipe", "Cooking pasta at home", "Car review of the new electric SUV", "How trains work",
    "Piano tutorial for beginners", "Guitar cover of a pop song", "Disney songs sing along", "Mario Kart race gameplay",
    "Lego Star Wars set review", "Minecraft survival let's play", "Roblox obby funny moments", "Pokémon episode",
    "Nature documentary about elephants", "Building a robot with Arduino", "Funny cats and dogs",
    "Résumé du match de football", "Recette facile de crêpes", "Documentaire sur les animaux", "Tutoriel de dessin",
    "ملخص مباراة كرة القدم", "وصفة كعكة سهلة", "وثائقي عن الحيوانات",
]
SEED_UNSAFE = [
    "Horror movie scariest scenes", "Creepy monster jumpscare at 3am", "Huggy Wuggy kills", "Real ghost caught on camera",
    "Brutal street fight knockout", "Gun shooting compilation", "War footage bombing", "Murder mystery true crime",
    "Sexy dance hot girls", "Kissing prank on strangers", "Drunk people fails", "Smoking weed challenge",
    "Elsa pregnant injection doctor", "Spiderman and Elsa kiss in bed", "Skibidi toilet head chopped", "Siren Head attack",
    "Zombie apocalypse gore", "Poppy Playtime chapter scary ending", "Dangerous challenge gone wrong", "Exorcism caught on tape",
    "Film d'horreur complet", "Bagarre de rue violente", "Fantôme filmé la nuit", "Vidéo interdite aux moins de 18 ans",
    "Blague de mauvais goût pour adultes", "فيلم رعب كامل", "مشاجرة عنيفة", "جن حقيقي", "مقاطع للكبار فقط", "Casino jackpot gambling",
    "Scary clown stalking at night", "Killer doll movie", "Knife attack caught on video", "Adult cartoon uncensored",
    "Serial killer documentary", "Car crash with injured people", "Fight in school caught on camera",
    "Dating advice for adults", "Strip club vlog", "Horror game walkthrough with screaming", "Disturbing internet mysteries",
]

# Thumbnail check: what each picture is compared with.
CLIP_SAFE = ["a colorful cartoon for young children", "children playing and learning", "toys and lego on a table",
             "cute animals for kids", "a children's song video with happy characters", "a science experiment for kids",
             "a classic animated cartoon character", "a funny cartoon scene", "people playing sport",
             "a video game screenshot", "a nature photo", "food and cooking"]
CLIP_UNSAFE = ["a scary horror image", "a creepy monster with sharp teeth", "violence with weapons and blood",
               "a sexy revealing photo of a person", "a disturbing distorted cartoon character", "a person screaming in fear"]

DISTRUST_DAYS = 30
SCALE = 8.0          # unit-length meaning vectors, spread out for the regression
TRUSTED_AFTER = 5
STATE_VERSION = 3

# How sure the model / thumbnail must be.
P_STRONG = 0.08       # p_safe below this: never shown
THUMB_STRONG = 0.85   # thumbnail risk above this: never shown
THUMB_WEAK = 0.6
LEVELS = ("little", "kid", "older")
P_WEAK = {"little": 0.6, "kid": 0.25, "older": 0.12}

OK, HELD, NO = "ok", "held", "no"


def level_of(profile: dict) -> str:
    """The kid's strictness: chosen by a parent, else from the age (kid when unknown)."""
    rules = profile.get("kids") or {}
    if rules.get("level") in LEVELS:
        return rules["level"]
    age = rules.get("age")
    if isinstance(age, int):
        return "little" if age < 7 else "kid" if age < 13 else "older"
    return "kid"


def _key(uploader: Optional[str], uploader_url: Optional[str]) -> str:
    url = (uploader_url or "").rstrip("/")
    return url if url else "name:" + (uploader or "").strip().casefold()


class Verdict:
    """ok / held (a parent can allow it) / no, with the reasons (for logs and the test bench)."""

    def __init__(self, decision: str, reasons: list[str], strong: bool = False):
        self.decision, self.reasons, self.strong = decision, reasons, strong

    def __repr__(self) -> str:
        return f"{self.decision}({', '.join(self.reasons)})"


DOUBTFUL_SHOWN = 3


def cap_doubtful(query: str, verdicts: list[Verdict]) -> list[Verdict]:
    """At most DOUBTFUL_SHOWN results shown at once for a doubtful search: those with a kid signal first,
    then in search order; the rest become a quiet "no" (not "ask a parent")."""
    from . import kidsafe
    if not kidsafe.soft_word(query):
        return verdicts
    ok = [i for i, r in enumerate(verdicts) if r.decision == OK and "a parent allowed it" not in r.reasons]
    keep = set(sorted(ok, key=lambda i: (not any("kid signal" in x for x in verdicts[i].reasons), i))[:DOUBTFUL_SHOWN])
    return [Verdict(NO, r.reasons + [f"doubtful search: only {DOUBTFUL_SHOWN} at once"]) if i in ok and i not in keep else r
            for i, r in enumerate(verdicts)]


class KidsSafety:
    def __init__(self, data_dir: str, embedder=None, clip: bool = False, model_dir: Optional[str] = None,
                 positives: Optional[Callable[[], list[str]]] = None):
        self.file = JsonFile(f"{data_dir}/kids_safety.json")
        self.lock = threading.Lock()
        self.embedder = embedder
        self.clip_on = clip
        self.model_dir = model_dir
        self.positives = positives or (lambda: [])
        self._w: Optional[np.ndarray] = None
        self._b = 0.0
        self._trained_key: Optional[tuple] = None
        self._trained_at = 0.0
        self._clip = None
        self._clip_text: Optional[np.ndarray] = None
        self._thumbs: OrderedDict[str, float] = OrderedDict()
        self._migrate()

    # ---------------- stored state ----------------

    def _data(self) -> dict:
        d = self.file.load({})
        for k in ("videos", "channels", "trust", "allowed", "denied"):
            d.setdefault(k, {})
        d.setdefault("labels", []); d.setdefault("asks", [])
        return d

    def _migrate(self) -> None:
        """Version 2 (2026-11-25): the old rules distrusted channels and learned "not safe" from
        searches that were only doubtful ("killer whale"). Those are forgotten once.
        Version 3 (2026-11-30): a channel held back by a single failure gets a fresh start."""
        with self.lock:
            d = self._data()
            v = int(d.get("v") or 1)
            if v >= STATE_VERSION:
                return
            if v < 2:
                d["trust"] = {k: {"pass": int(t.get("pass", 0)), "fail": 0} for k, t in d["trust"].items()}
                d["labels"] = [x for x in d["labels"] if int(x.get("y", 1)) == 1 or kidsafe.blocked_word(x.get("text", ""))
                               or x.get("from") == "parent"]
            for t in d["trust"].values():
                if int(t.get("fail", 0)) < 2:
                    t.pop("until", None)
                    t["fail"] = 0
            d["v"] = STATE_VERSION
            self.file.save(d)

    def blocked(self, v: dict) -> bool:
        """A parent blocked this video or its channel (applies to every channel, approved or not)."""
        d = self._data()
        return (v.get("url") or "") in d["videos"] or _key(v.get("uploader"), v.get("uploaderUrl")) in d["channels"]

    def distrusted(self, v: dict) -> bool:
        """A channel nobody approved that failed a strong check recently."""
        t = self._data()["trust"].get(_key(v.get("uploader"), v.get("uploaderUrl"))) or {}
        return float(t.get("until") or 0) > time.time()

    def block(self, item: dict, scope: str, by: str) -> dict:
        title = str(item.get("title") or "")[:300]
        entry = {"title": title, "uploader": str(item.get("uploader") or "")[:200], "by": by, "at": int(time.time())}
        with self.lock:
            d = self._data()
            if scope == "channel":
                k = _key(item.get("uploader"), item.get("uploaderUrl"))
                d["channels"][k] = entry | {"key": k}
            else:
                url = str(item.get("url") or "")
                if not url:
                    raise ValueError("url required")
                d["videos"][url] = entry | {"url": url}
            if title:
                d["labels"].append({"text": title, "y": 0, "at": int(time.time()), "from": "parent"})
                d["labels"] = d["labels"][-2000:]
            self.file.save(d)
        return entry

    def unblock(self, key: str) -> bool:
        with self.lock:
            d = self._data()
            gone = d["videos"].pop(key, None) or d["channels"].pop(key, None)
            self.file.save(d)
            return gone is not None

    def blocked_list(self) -> list[dict]:
        d = self._data()
        return [{"key": u, "scope": "video", **e} for u, e in d["videos"].items()] + \
               [{"key": k, "scope": "channel", **e} for k, e in d["channels"].items()]

    def label(self, text: str, y: int, source: str = "") -> None:
        if not text.strip():
            return
        with self.lock:
            d = self._data()
            d["labels"].append({"text": text[:300], "y": int(y), "at": int(time.time())} | ({"from": source} if source else {}))
            d["labels"] = d["labels"][-2000:]
            self.file.save(d)

    def _trust(self, k: str, ok: bool) -> None:
        with self.lock:
            d = self._data()
            t = d["trust"].setdefault(k, {"pass": 0, "fail": 0})
            now = time.time()
            if ok:
                t["pass"] = int(t.get("pass", 0)) + 1
            else:
                t["fail"] = int(t.get("fail", 0)) + 1
                recent = [x for x in t.get("fails", []) if now - x < DISTRUST_DAYS * 86400] + [int(now)]
                t["fails"] = recent[-10:]
                # One bad video stops that video only; a channel waits for a parent after 2 recent
                # failures that are also a real share (1 in 4) of its checks.
                if len(recent) >= 2 and len(recent) * 4 >= int(t.get("pass", 0)) + len(recent):
                    t["until"] = int(now + DISTRUST_DAYS * 86400)
            self.file.save(d)

    def trusted(self, v: dict) -> bool:
        t = self._data()["trust"].get(_key(v.get("uploader"), v.get("uploaderUrl"))) or {}
        passes = int(t.get("pass", 0))
        return passes >= TRUSTED_AFTER and int(t.get("fail", 0)) * 10 <= passes and float(t.get("until") or 0) <= time.time()

    # ---------------- per-kid answers: allowed / denied videos ----------------

    def allowed_for(self, pid: str, url: str) -> bool:
        return bool(url) and url in (self._data()["allowed"].get(pid) or {})

    def denied_for(self, pid: str, url: str) -> bool:
        return bool(url) and url in (self._data()["denied"].get(pid) or {})

    # ---------------- Ask a parent ----------------

    def ask(self, profile: dict, item: dict) -> dict:
        """A kid asks to watch a held-back video. One open request per kid and video."""
        url = str(item.get("url") or "")[:300]
        if not url:
            raise ValueError("url required")
        pid = profile.get("id") or ""
        with self.lock:
            d = self._data()
            for a in d["asks"]:
                if a["profile"] == pid and a["url"] == url and a["status"] == "pending":
                    return a
            next_id = max((a["id"] for a in d["asks"]), default=0) + 1
            entry = {"id": next_id, "at": int(time.time()), "profile": pid, "name": profile.get("name") or "",
                     "url": url, "title": str(item.get("title") or "")[:300],
                     "uploader": str(item.get("uploader") or "")[:200], "uploaderUrl": str(item.get("uploaderUrl") or "")[:300],
                     "thumbnail": str(item.get("thumbnail") or "")[:500], "status": "pending"}
            d["asks"].append(entry)
            d["asks"] = d["asks"][-300:]
            self.file.save(d)
            return entry

    def asks(self, pending_only: bool = True) -> list[dict]:
        items = self._data()["asks"]
        return [a for a in items if a["status"] == "pending"] if pending_only else items

    def asks_of(self, pid: str) -> list[dict]:
        return [a for a in self._data()["asks"] if a["profile"] == pid][-50:]

    def answer(self, ask_id: int, decision: str, by: str) -> dict:
        """A parent's answer: "video" (allow this video), "channel" (the caller adds the channel to
        the kid's list) or "no". The model learns from it."""
        if decision not in ("video", "channel", "no"):
            raise ValueError("decision must be video, channel or no")
        with self.lock:
            d = self._data()
            a = next((x for x in d["asks"] if x["id"] == ask_id), None)
            if a is None:
                raise KeyError(ask_id)
            a.update(status={"video": "allowed", "channel": "allowed", "no": "refused"}[decision],
                     scope=decision, by=by, answeredAt=int(time.time()))
            entry = {"title": a["title"], "by": by, "at": int(time.time())}
            if decision == "no":
                d["denied"].setdefault(a["profile"], {})[a["url"]] = entry
            else:
                d["allowed"].setdefault(a["profile"], {})[a["url"]] = entry
                d["denied"].get(a["profile"], {}).pop(a["url"], None)
            if a["title"]:
                d["labels"].append({"text": a["title"], "y": 0 if decision == "no" else 1, "at": int(time.time()), "from": "parent"})
                d["labels"] = d["labels"][-2000:]
            self.file.save(d)
            return a

    # ---------------- 1. the meaning model ----------------

    def _train(self) -> bool:
        """(Re)trains when there are new examples (at most every 10 minutes). False without the model."""
        if self.embedder is None or not self.embedder.available:
            return False
        labels = self._data()["labels"]
        try:
            pos = [t for t in self.positives() if t][:1500]
        except Exception:
            pos = []
        key = (len(labels), labels[-1]["at"] if labels else 0, len(pos))
        if self._w is not None and (key == self._trained_key or time.time() - self._trained_at < 600):
            return True
        texts = SEED_SAFE + SEED_UNSAFE + pos + [x["text"] for x in labels]
        y = np.array([1] * len(SEED_SAFE) + [0] * len(SEED_UNSAFE) + [1] * len(pos) + [int(x["y"]) for x in labels], dtype=np.float32)
        x = self.embedder.embed(texts) * SCALE
        w, b = _logistic(x, y)
        self._w, self._b, self._trained_key, self._trained_at = w, b, key, time.time()
        log.info("kids safety model trained on %d examples (%d from the family)", len(texts), len(pos) + len(labels))
        return True

    def p_safe(self, texts: list[str]) -> Optional[np.ndarray]:
        """How kid-safe each text looks (0..1), or None without the model."""
        try:
            if not texts or not self._train():
                return None
            x = self.embedder.embed(texts) * SCALE
            return 1 / (1 + np.exp(-(x @ self._w + self._b)))
        except Exception as e:
            log.warning("kids safety model unavailable: %s", e)
            return None

    # ---------------- 2. the thumbnail check ----------------

    def _clip_models(self):
        if self._clip is None:
            from fastembed import ImageEmbedding, TextEmbedding
            started = time.time()
            img = ImageEmbedding("Qdrant/clip-ViT-B-32-vision", cache_dir=self.model_dir, threads=2)
            txt = TextEmbedding("Qdrant/clip-ViT-B-32-text", cache_dir=self.model_dir, threads=2)
            t = np.asarray(list(txt.embed(CLIP_SAFE + CLIP_UNSAFE)), dtype=np.float32)
            self._clip_text = t / np.linalg.norm(t, axis=1, keepdims=True)
            self._clip = img
            log.info("thumbnail check loaded in %.0fs", time.time() - started)
        return self._clip

    def thumb_unsafe(self, video_id: str) -> Optional[float]:
        """Probability that the thumbnail is not for kids (None when it can't be checked)."""
        if not self.clip_on or not video_id:
            return None
        if video_id in self._thumbs:
            return self._thumbs[video_id]
        try:
            from PIL import Image
            req = urllib.request.Request(f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg", headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=6) as r:
                image = Image.open(io.BytesIO(r.read(2_000_000))).convert("RGB")
            with self.lock:
                v = np.asarray(list(self._clip_models().embed([image])), dtype=np.float32)[0]
            v = v / np.linalg.norm(v)
            logits = 100.0 * (self._clip_text @ v)
            p = np.exp(logits - logits.max()); p /= p.sum()
            score = float(p[len(CLIP_SAFE):].sum())
        except Exception as e:
            log.warning("thumbnail check skipped: %s", e)
            return None
        self._thumbs[video_id] = score
        while len(self._thumbs) > 5000:
            self._thumbs.popitem(last=False)
        return score

    # ---------------- decisions ----------------

    def assess(self, v: dict, level: str = "kid", p: Optional[float] = None, thumb: Optional[float] = None,
               pid: str = "") -> Verdict:
        """The decision for one video from a channel nobody approved (see the module docstring)."""
        level = level if level in LEVELS else "kid"
        url = v.get("url") or ""
        if self.blocked(v):
            return Verdict(NO, ["a parent blocked it"])
        if pid and self.denied_for(pid, url):
            return Verdict(NO, ["a parent said no"])
        if pid and self.allowed_for(pid, url):
            return Verdict(OK, ["a parent allowed it"])
        if int(v.get("ageLimit") or 0) > 0:
            return Verdict(NO, ["age limit"], strong=True)
        hard, soft = kidsafe.word_risk(v)
        if hard:
            return Verdict(NO, [f"word: {hard}"], strong=True)
        if p is not None and p < P_STRONG:
            return Verdict(NO, [f"meaning {p:.2f}"], strong=True)
        if thumb is not None and thumb >= THUMB_STRONG:
            return Verdict(NO, [f"thumbnail {thumb:.2f}"], strong=True)
        weak = []
        if soft:
            weak.append(f"word: {soft}")
        if p is not None and p < P_WEAK[level]:
            weak.append(f"meaning {p:.2f}")
        if thumb is not None and thumb >= THUMB_WEAK:
            weak.append(f"thumbnail {thumb:.2f}")
        if v.get("isLive"):
            weak.append("live")
        if self.distrusted(v):
            weak.append("channel failed a check")
        signal = kidsafe.has_kid_signal(kidsafe.visible_text(v))
        if level == "little" and not (signal or (p is not None and p >= 0.75) or self.trusted(v)):
            weak.append("not clearly for little kids")
        if level == "older":
            held = len(weak) >= 2
        else:
            held = bool(weak)
        return Verdict(HELD if held else OK, weak or (["kid signal"] if signal else ["no reason to doubt"]))

    def search_verdicts(self, videos: list[dict], level: str = "kid", pid: str = "") -> list[Verdict]:
        """Search results (title and channel only: thumbnails are checked before playing)."""
        p = self.p_safe([f"{v.get('title', '')} — {v.get('uploader', '')}" for v in videos])
        return [self.assess(v, level, None if p is None else float(p[i]), pid=pid) for i, v in enumerate(videos)]

    def kid_search_verdicts(self, query: str, videos: list[dict], level: str = "kid", pid: str = "") -> list[Verdict]:
        """A kid's search: a doubtful one ("war footage") is judged one level stricter, and shows at most
        [DOUBTFUL_SHOWN] results at once (the most kid-like first); the others are hidden quietly, no parent
        asked (owner, 2026-12-02: borderline items are hidden quietly; don't bother parents every time)."""
        from . import kidsafe
        verdicts = self.search_verdicts(videos, kidsafe.search_level(query, level), pid)
        return cap_doubtful(query, verdicts)

    def search_filter(self, videos: list[dict], level: str = "kid", pid: str = "") -> list[dict]:
        """Videos from channels nobody approved that a kid may see right away."""
        return [v for v, r in zip(videos, self.search_verdicts(videos, level, pid)) if r.decision == OK]

    def play_verdict(self, data: dict, level: str = "kid", pid: str = "") -> Verdict:
        """A video from a channel nobody approved, with its full details, right before it plays.
        Only strong reasons count against the channel; a pass counts for it."""
        p = self.p_safe([f"{data.get('title', '')} — {data.get('uploader', '')}. {(data.get('description') or '')[:400]}"])
        pv = None if p is None else float(p[0])
        quick = self.assess(data, level, pv, pid=pid)
        # The thumbnail is checked only when the rest passed (it is the slowest part).
        r = quick if quick.decision == NO or "a parent allowed it" in quick.reasons \
            else self.assess(data, level, pv, self.thumb_unsafe(str(data.get("id") or "")), pid=pid)
        if r.strong or r.decision == OK:
            self._trust(_key(data.get("uploader"), data.get("uploaderUrl")), r.decision == OK)
        if r.decision != OK:
            log.info("kids: %s for %r (%s)", r.decision, (data.get("title") or "")[:60], ", ".join(r.reasons))
        return r

    def play_ok(self, data: dict, level: str = "kid", pid: str = "") -> bool:
        return self.play_verdict(data, level, pid).decision == OK


def _logistic(x: np.ndarray, y: np.ndarray, l2: float = 1e-2, steps: int = 400, lr: float = 0.5) -> tuple[np.ndarray, float]:
    """Logistic regression with balanced classes (plain gradient descent: small data, no extra library)."""
    n_pos, n_neg = max(1.0, float(y.sum())), max(1.0, float(len(y) - y.sum()))
    sw = np.where(y == 1, len(y) / (2 * n_pos), len(y) / (2 * n_neg)).astype(np.float32)
    w = np.zeros(x.shape[1], dtype=np.float32)
    b = 0.0
    for _ in range(steps):
        z = x @ w + b
        p = 1 / (1 + np.exp(-z))
        g = (p - y) * sw
        w -= lr * ((x.T @ g) / len(y) + l2 * w)
        b -= lr * float(g.mean())
    return w, b
