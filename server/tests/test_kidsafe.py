"""Kids search: safe for kids without forbidding everything.

Only clearly-not-for-kids searches are refused (and tell a parent); videos are held back for a
real reason, never for not *looking* made for kids; held-back ones can be asked for.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import kidsafe  # noqa: E402
from test_family import AUTH, BLUEY, client, kid_headers, make_kid, vid  # noqa: E402,F401


def test_words():
    assert kidsafe.blocked_word("S3XY video") == "sexy"
    assert kidsafe.blocked_word("s e x") == "sex"
    assert kidsafe.blocked_word("film d'horreur") is not None
    assert kidsafe.blocked_word("فيلم رعب") is not None
    assert kidsafe.blocked_word("huggy wuggy") is not None
    assert kidsafe.blocked_word("learn skills for kids") is None        # "kill" inside a word is fine
    assert kidsafe.blocked_word("dinosaurs") is None
    # Violence against people is refused outright, not just "doubtful" (owner, 2026-11-25).
    for q in ("kill people", "Killing People compilation", "how to kill someone", "tuer des gens", "comment tuer"):
        assert kidsafe.blocked_word(q) is not None, q
    # Often harmless words never refuse a search (owner, 2026-11-25: "killer whale" was refused).
    for q in ("killer whale", "pink panther", "ghostbusters cartoon", "pillow fight", "star wars lego", "nerf war",
              "spongebob bikini bottom", "casper the friendly ghost", "monster truck", "tom and jerry"):
        assert kidsafe.blocked_word(q) is None, q
    assert kidsafe.soft_word("killer whale facts") is None and kidsafe.soft_word("killer doll") == "killer"
    assert kidsafe.kid_query("volcans", ["FR"]) == "volcans pour enfants"
    assert kidsafe.kid_query("cartoon cars", []) == "cartoon cars"
    assert kidsafe.looks_kid_safe("Dinosaurs for kids | Learn names", "Fun Channel")
    assert kidsafe.looks_kid_safe("Pink Panther Saves the Day! | 30 Minute Compilation", "Official Pink Panther")
    assert kidsafe.looks_kid_safe("Top 10 cars 2026", "Auto News")                 # no kid word needed
    assert not kidsafe.looks_kid_safe("Scary dinosaur jumpscare", "Fun Channel")
    # Descriptions are not checked (full of noise: "fights", "for kids and adults", links).
    assert kidsafe.looks_kid_safe("Tom and Jerry", "WB Kids", description="Tom fights Jerry, for adults too")


def test_kid_search_and_play(client, monkeypatch):
    c, main = client
    make_kid(c)
    asked = []

    def search(q, *a):
        asked.append(q)
        return [vid("a", "Bluey ep 1", BLUEY["name"]), vid("b", "Dinosaurs for kids", "Fun Learning"),
                vid("c", "Dinosaur horror", "Fun Learning"), vid("d", "Car review", "Auto News"),
                vid("e", "Pink Panther Saves the Day | Compilation", "Official Pink Panther"),
                vid("f", "Killer doll in the attic", "Odd Toys")]

    monkeypatch.setattr(main.catalog, "search", search)
    monkeypatch.setattr(main.catalog, "enrich_dates", lambda v, **kw: v)
    titles = [v["title"] for v in c.get("/search", params={"q": "volcanoes"}, headers=kid_headers()).json()["results"]]
    assert titles == ["Bluey ep 1", "Dinosaurs for kids", "Car review", "Pink Panther Saves the Day | Compilation"]
    assert sorted(asked[-2:]) == ["volcanoes", "volcanoes for kids"]          # as typed and steered
    # Apps that know "Ask a parent" also get the held-back ones (never the clearly unsafe ones).
    res = c.get("/search", params={"q": "volcanoes", "held": 1}, headers=kid_headers()).json()["results"]
    assert [(v["title"], v.get("held", False)) for v in res][-1] == ("Killer doll in the attic", True)
    assert "Dinosaur horror" not in [v["title"] for v in res]

    r = c.get("/search", params={"q": "horror movie"}, headers=kid_headers())
    assert r.status_code == 403 and "else" in r.json()["detail"]
    assert c.get("/search", params={"q": "killer whale"}, headers=kid_headers()).status_code == 200
    alerts = c.get("/kid-alerts", headers=AUTH).json()
    assert alerts["alerts"][-1]["text"] == "horror movie" and alerts["alerts"][-1]["name"] == "Yanis"
    assert c.get("/kid-alerts", params={"since": alerts["last"]}, headers=AUTH).json()["alerts"] == []
    assert c.get("/kid-alerts", headers=kid_headers()).status_code == 403        # a kid can't read them
    c.post("/search-history", headers=kid_headers(), json={"query": "horror movie"})
    assert "horror movie" not in c.get("/suggestions", params={"q": "hor"}, headers=kid_headers()).json()["suggestions"]

    payload = {"title": "Pink Panther Saves the Day", "uploader": "Official Pink Panther",
               "uploaderUrl": "https://www.youtube.com/@pink", "description": "Pink fights the little man",
               "ageLimit": 0, "streams": []}
    monkeypatch.setattr(main.extractor, "extract", lambda url: dict(payload))
    url = "https://www.youtube.com/watch?v=e"
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 200
    payload.update(title="Scary jumpscare at the end")
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403
    payload.update(title="Killer doll in the attic")
    r = c.get("/extract", params={"url": url}, headers=kid_headers())
    assert r.status_code == 403 and r.headers.get("X-BipPlay-Kids") == "ask"
    payload.update(title="Pink Panther Saves the Day", ageLimit=18)
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403


def test_ask_a_parent(client, monkeypatch):
    c, main = client
    make_kid(c)
    payload = {"title": "Killer doll in the attic", "uploader": "Odd Toys", "uploaderUrl": "https://www.youtube.com/@odd",
               "ageLimit": 0, "streams": []}
    monkeypatch.setattr(main.extractor, "extract", lambda url: dict(payload))
    url = "https://www.youtube.com/watch?v=k"
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403

    item = {"url": url, "title": payload["title"], "uploader": "Odd Toys", "uploaderUrl": "https://www.youtube.com/@odd"}
    assert c.post("/kids/ask", headers=AUTH, json=item).status_code == 400          # kids only
    ask = c.post("/kids/ask", headers=kid_headers(), json={"url": url}).json()["ask"]  # from the player: link only
    assert ask["title"] == payload["title"] and ask["uploader"] == "Odd Toys"
    again = c.post("/kids/ask", headers=kid_headers(), json=item).json()["ask"]
    assert again["id"] == ask["id"] and ask["status"] == "pending"
    alerts = c.get("/kid-alerts", headers=AUTH).json()["alerts"]
    assert [a["kind"] for a in alerts] == ["ask"] and alerts[0]["ask"] == ask["id"]
    assert [a["id"] for a in c.get("/kids/asks", headers=AUTH).json()["items"]] == [ask["id"]]

    assert c.post(f"/kids/asks/{ask['id']}", headers=kid_headers(), json={"decision": "video"}).status_code == 403
    assert c.post(f"/kids/asks/{ask['id']}", headers=AUTH, json={"decision": "video"}).status_code == 200
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 200
    mine = c.get("/kids/asks", headers=kid_headers()).json()["items"]
    assert mine[0]["status"] == "allowed" and c.get("/kids/asks", headers=AUTH).json()["items"] == []

    # The whole channel: added to the kid's list.
    other = dict(item, url="https://www.youtube.com/watch?v=k2")
    ask2 = c.post("/kids/ask", headers=kid_headers(), json=other).json()["ask"]
    c.post(f"/kids/asks/{ask2['id']}", headers=AUTH, json={"decision": "channel"})
    kid = next(p for p in c.get("/profiles", headers=AUTH).json()["profiles"] if p["id"] == "yanis")
    assert "https://www.youtube.com/@odd" in [ch["url"] for ch in kid["kids"]["allowedChannels"]]

    # No: hidden for this kid, and the model learns from it.
    payload.update(uploader="Other", uploaderUrl="https://www.youtube.com/@other")
    third = dict(item, url="https://www.youtube.com/watch?v=k3", uploader="Other", uploaderUrl="https://www.youtube.com/@other")
    ask3 = c.post("/kids/ask", headers=kid_headers(), json=third).json()["ask"]
    c.post(f"/kids/asks/{ask3['id']}", headers=AUTH, json={"decision": "no"})
    r = c.get("/extract", params={"url": third["url"]}, headers=kid_headers())
    assert r.status_code == 403 and r.headers.get("X-BipPlay-Kids") is None
    assert c.post(f"/kids/asks/{ask3['id']}", headers=AUTH, json={"decision": "maybe"}).status_code == 400
    assert c.post("/kids/asks/999", headers=AUTH, json={"decision": "no"}).status_code == 404


def test_strictness_is_saved_with_the_profile(client):
    c, main = client
    assert make_kid(c, level="older")["kids"]["level"] == "older"
    assert make_kid(c, level="strictest")["kids"]["level"] is None          # unknown: from the age


def test_the_phone_has_the_same_words():
    """The phone checks kids searches with these words while the home server is away
    (core/src/main/assets/kids_words.json). Regenerate it when the lists change."""
    import json
    path = os.path.join(os.path.dirname(__file__), "..", "..", "core", "src", "main", "assets", "kids_words.json")
    with open(path, encoding="utf-8") as f:
        d = json.load(f)
    assert d["hard"] == kidsafe.HARD and d["soft"] == kidsafe.SOFT
    assert d["safe"] == kidsafe.SAFE_PHRASES and d["signals"] == kidsafe.KID_SIGNALS
    assert d["suffix"] == kidsafe._SUFFIX, "update core/src/main/assets/kids_words.json too"


def test_a_confusing_search_asks_the_parent_right_away(client, monkeypatch):
    """Owner, 2026-11-30: "if there is confusion the parent will be contacted right away" — most
    results held back: one request per channel goes to the parents at once, and the search is in
    the kid's activity."""
    c, main = client
    make_kid(c)
    ghosts = [{"url": f"https://www.youtube.com/watch?v=g{i}", "title": f"Ghost hunt part {i}",
               "uploader": f"Ghost Club {i % 2}", "uploaderUrl": f"https://www.youtube.com/@ghost{i % 2}"} for i in range(6)]
    monkeypatch.setattr(main.catalog, "search", lambda q, limit=30, order="relevance": [dict(v) for v in ghosts])
    r = c.get("/search", params={"q": "ghost hunt", "held": 1}, headers=kid_headers())
    assert r.status_code == 200 and all(x.get("held") for x in r.json()["results"])
    alerts = [a for a in c.get("/kid-alerts", headers=AUTH).json()["alerts"] if a["kind"] == "doubtful_search"]
    assert len(alerts) == 1 and alerts[0]["text"] == "ghost hunt" and alerts[0]["held"] == 6
    asks = c.get("/kids/asks", headers=AUTH).json()["items"]
    assert sorted(a["uploader"] for a in asks) == ["Ghost Club 0", "Ghost Club 1"]   # one per channel
    c.get("/search", params={"q": "ghost hunt", "held": 1}, headers=kid_headers())     # once a day, not again
    assert len([a for a in c.get("/kid-alerts", headers=AUTH).json()["alerts"] if a["kind"] == "doubtful_search"]) == 1
    kid = next(p for p in c.get("/report", headers=AUTH).json()["profiles"] if p["id"] == "yanis")
    assert kid["searches"][0]["q"] == "ghost hunt" and kid["searches"][0]["outcome"] == "doubtful"
