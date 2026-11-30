import os
import random
import sys
import zlib

import numpy as np
import pytest

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import ml, recommend  # noqa: E402

NOW = 1_800_000_000.0
NOW_MS = int(NOW * 1000)

# Fake "meaning": each topic is one axis; words in any language map to the same axis,
# which is what the real multilingual model does for these titles.
TOPICS = {
    0: ["space", "trous noirs", "black hole", "الثقوب", "galaxy"],
    1: ["formula 1", "f1", "grand prix"],
    2: ["lofi", "chill"],
    3: ["woodworking", "workbench", "chisel", "dovetail"],
    4: ["couscous", "recette"],
}


def fake_backend(texts):
    out = np.zeros((len(texts), ml.DIM), dtype=np.float32)
    for i, t in enumerate(texts):
        low = t.lower()
        for axis, words in TOPICS.items():
            if any(w in low for w in words):
                out[i, axis] = 1.0
        rng = np.random.default_rng(zlib.crc32(low.encode()))
        out[i, 10:] = rng.normal(0, 0.01, ml.DIM - 10)  # small "noise" so texts differ
    return out


def embedder(tmp_path=None):
    return ml.Embedder(cache_path=str(tmp_path / "emb.npz") if tmp_path else None, model_dir=None,
                       backend=fake_backend)


def video(vid, title, uploader="Chan", views=1000, duration=300):
    return {"kind": "video", "url": f"https://www.youtube.com/watch?v={vid}", "title": title,
            "uploader": uploader, "durationSec": duration, "views": views, "thumbnail": None}


def test_embedder_caches_and_persists(tmp_path):
    calls = []

    def counting(texts):
        calls.append(len(texts))
        return fake_backend(texts)

    e = ml.Embedder(str(tmp_path / "emb.npz"), None, backend=counting)
    a = e.embed(["Black hole documentary", "F1 Monaco"])
    e.embed(["Black hole documentary"])
    assert calls == [2]                       # second call served from cache
    assert np.allclose(np.linalg.norm(a, axis=1), 1, atol=1e-3)
    e.save()
    again = ml.Embedder(str(tmp_path / "emb.npz"), None, backend=counting)
    again.embed(["F1 Monaco"])
    assert calls == [2]                       # loaded from disk


def test_kmeans_separates_topics():
    e = embedder()
    titles = ["space a", "galaxy b", "black hole c", "lofi d", "chill e", "lofi f"]
    vecs = e.embed(titles)
    _, assign = ml.spherical_kmeans(vecs, np.ones(len(titles)), 2)
    assert len(set(assign[:3])) == 1 and len(set(assign[3:])) == 1 and assign[0] != assign[3]


def test_near_duplicates_drops_reuploads():
    e = embedder()
    vecs = e.embed(["F1 Monaco grand prix highlights", "F1 Monaco grand prix highlights", "lofi beats"])
    assert ml.near_duplicates(vecs, [0, 1, 2], threshold=0.95) == {1}


def test_discovers_interest_you_never_picked():
    e = embedder()
    titles = ["Woodworking workbench build", "Dovetail joints by hand woodworking",
              "Sharpening a chisel for woodworking", "Lofi chill mix"]
    vecs = e.embed(titles)
    c, cw, assign = ml.taste_profiles(vecs, np.ones(len(titles)), max_k=2)
    ivecs = e.embed(["Lofi & chill. lofi chill beats"])
    found = ml.discover_interests(titles, assign, c, cw, ivecs)
    assert found and "woodworking" in found[0]["query"]


def test_ranker_learns_and_ranks():
    rng = np.random.default_rng(0)
    x = rng.random((200, len(ml.FEATURES)))
    y = (x[:, 0] + 0.2 * rng.random(200) > 0.6).astype(float)  # sim_taste decides
    model = ml.train_ranker(x, y)
    assert model["auc"] > 0.9
    p = ml.predict(model, np.array([[0.95] + [0.5] * (len(ml.FEATURES) - 1), [0.05] + [0.5] * (len(ml.FEATURES) - 1)]))
    assert p[0] > p[1]
    assert ml.train_ranker(x[:10], y[:10]) is None            # not enough data
    assert ml.model_weight(0) == 0 and ml.model_weight(1000) == 0.7


def test_labels_from_impressions_and_outcomes():
    u = lambda v: f"https://www.youtube.com/watch?v={v}"  # noqa: E731
    events = [{"url": u(k), "type": "shown", "ts": NOW_MS - 10 * 3600_000} for k in "abcde"]
    events += [{"url": u("e"), "type": "shown", "ts": NOW_MS}, {"url": u("b"), "type": "open", "ts": NOW_MS}]
    state = {
        "history": {u("a"): {"durationMs": 100_000, "positionMs": 90_000, "updatedAt": NOW_MS},
                    u("b"): {"durationMs": 600_000, "positionMs": 5_000, "updatedAt": NOW_MS}},
        "likes": {u("c"): {"rating": -1, "updatedAt": NOW_MS}},
    }
    labels = ml.label_examples(events, state, {"notInterested": [u("d")]}, NOW_MS)
    assert labels == {u("a"): 1, u("b"): 0, u("c"): 0, u("d"): 0, u("e"): 0}


def test_feed_matches_meaning_across_languages():
    profile = recommend.clean_profile({"interests": [
        {"id": "music.lofi", "label": "Lofi & chill", "queries": ["lofi beats"], "keywords": ["lofi"]}]})
    state = {"likes": {"https://www.youtube.com/watch?v=liked": {
        "title": "Black hole documentary", "uploader": "Astro", "rating": 1, "updatedAt": NOW_MS}}}
    results = {
        "lofi beats": [video("f1", "Formula 1 Monaco grand prix", "Motor"),
                       video("fr", "Les trous noirs expliqués", "Science FR"),
                       video("lo", "Lofi chill beats to study", "Lofi Girl")],
        "black hole documentary": [],
    }
    out = recommend.build_feed_ex(profile, state, lambda q, n: [dict(v) for v in results.get(q, [])],
                                  lambda u, n: {"entries": []}, now_s=NOW, rng=random.Random(1),
                                  pause_s=0, ml=recommend.MLContext(embedder(), seed=1))
    order = [i["url"].rsplit("=", 1)[1] for i in out["items"]]
    reasons = {i["url"].rsplit("=", 1)[1]: i["reason"] for i in out["items"]}
    assert order.index("fr") < order.index("f1")          # French black-hole video beats F1
    assert reasons["fr"] == "Because you liked “Black hole documentary”"
    assert reasons["lo"] == "Because you like Lofi & chill"
    assert out["stats"]["embeddings"] is True
    assert "features" in out["items"][0] and len(out["items"][0]["features"]) == len(ml.FEATURES)


def test_service_trains_from_events(tmp_path):
    svc = recommend.FeedService(str(tmp_path), lambda: {}, None, None, start_thread=False)
    svc.profile_file.save({"interests": [{"id": "x", "label": "X", "queries": ["q"], "keywords": []}]})
    rng = np.random.default_rng(1)
    store, events, likes = {}, [], {}
    for k in range(80):
        url = f"https://www.youtube.com/watch?v=v{k}"
        taste = float(rng.random())
        store[url] = {"f": [taste] + [0.5] * (len(ml.FEATURES) - 1), "g": "interest:x" if k % 2 else "subscriptions", "t": NOW_MS}
        events.append({"url": url, "type": "shown", "ts": NOW_MS})
        likes[url] = {"rating": 1 if taste > 0.5 else -1, "updatedAt": NOW_MS}
    svc.features_file.save(store)
    svc.events.append(events)
    model, outcomes = svc.train(svc.profile_file.load(None), {"likes": likes})
    assert model is not None and model["n"] == 80 and model["auc"] > 0.9
    assert sum(sum(v) for v in outcomes.values()) == 80
    assert os.path.exists(tmp_path / "ranker.json")


def test_clean_events_validation():
    raw = {"events": [
        {"url": "https://www.youtube.com/watch?v=1", "type": "shown", "ts": 5, "device": "tv"},
        {"url": "https://evil.com/x", "type": "shown"},
        {"url": "https://www.youtube.com/watch?v=2", "type": "hack"},
        "junk",
    ]}
    out = ml.clean_events(raw, NOW_MS)
    assert out == [{"url": "https://www.youtube.com/watch?v=1", "type": "shown", "ts": 5, "device": "tv"}]
    with pytest.raises(ValueError):
        ml.clean_events([1, 2], NOW_MS)


def test_events_endpoint(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    auth = {"Authorization": "Bearer " + "t" * 32}
    assert c.post("/events", json={"events": []}).status_code == 401
    assert c.post("/events", content=b"[]", headers=auth).status_code == 400
    r = c.post("/events", headers=auth, json={"events": [
        {"url": "https://www.youtube.com/watch?v=1", "type": "open", "device": "phone"}]})
    assert r.json() == {"ok": True, "added": 1}


def test_diversify_spreads_interests():
    ranked = [{"uploader": f"c{i}", "reason": "Because you like EV", "score": 10 - i} for i in range(6)]
    ranked += [{"uploader": "s", "reason": "Because you like Space", "score": 1},
               {"uploader": "r", "reason": "Because you like Rap", "score": 0.5}]
    out = recommend.diversify(ranked, top=20, per_channel=2, per_topic=3, window=40)  # explicit cap
    assert [c["reason"][17:] for c in out[:5]] == ["EV", "EV", "EV", "Space", "Rap"]


def test_liked_and_reuploads_are_not_recommended():
    likes = {"https://www.youtube.com/watch?v=ep1": {"title": "Sultan Achour S1 EP1", "rating": 1, "updatedAt": NOW_MS}}
    results = {"q": [video("ep1", "Sultan Achour S1 EP1"), video("re", "SULTAN ACHOUR s1 ep1!"),
                     video("ep4", "Sultan Achour S1 EP4")]}
    profile = recommend.clean_profile({"interests": [{"id": "x", "label": "X", "queries": ["q"], "keywords": []}]})
    feed = recommend.build_feed(profile, {"likes": likes}, lambda q, n: [dict(v) for v in results.get(q, [])],
                                lambda u, n: {"entries": []}, now_s=NOW, rng=random.Random(1), pause_s=0)
    assert [f["url"].rsplit("=", 1)[1] for f in feed] == ["ep4"]


def _feed(profile, results, **kw):
    return recommend.build_feed_ex(profile, {}, lambda q, n: [dict(v) for v in results.get(q, [])],
                                   lambda u, n: {"entries": []}, now_s=NOW, rng=random.Random(3),
                                   pause_s=0, **kw)


def _ids(out):
    return [i["url"].rsplit("=", 1)[1] for i in out["items"]]


def test_language_filter_for_english_only_profile():
    profile = recommend.clean_profile({"languages": ["EN", "XX"], "interests": [
        {"id": "s", "label": "Space", "queries": ["q"], "keywords": ["space", "trous", "الثقوب"]}]})
    assert profile["languages"] == ["EN"]
    results = {"q": [video("ar", "الثقوب السوداء وثائقي space", views=900000),
                     video("fr", "Les trous noirs expliqués dans l'espace", views=900000),
                     video("en", "What are black holes in space?", views=1000)]}
    out = _feed(profile, results)
    assert _ids(out)[0] == "en" and out["stats"]["otherLanguage"] == 2


def test_fatigue_sinks_videos_shown_but_never_opened():
    profile = recommend.clean_profile({"interests": [{"id": "s", "label": "S", "queries": ["q"], "keywords": ["space"]}]})
    results = {"q": [video("tired", "space one", views=5000), video("fresh", "space two", views=5000)]}
    assert _ids(_feed(profile, results, shown_counts={"https://www.youtube.com/watch?v=tired": 3}))[0] == "fresh"


def test_verified_dates_make_new_fast_risers_win():
    profile = recommend.clean_profile({"interests": [{"id": "s", "label": "S", "queries": ["q"], "keywords": ["space"]}]})
    results = {"q": [video("old", "space classic", views=2_000_000), video("new", "space news", views=60_000)]}
    dates = {"https://www.youtube.com/watch?v=old": NOW_MS - 2000 * 86_400_000,
             "https://www.youtube.com/watch?v=new": NOW_MS - 2 * 86_400_000}
    out = _feed(profile, results, dates=lambda urls: {u: dates[u] for u in urls if u in dates})
    assert _ids(out)[0] == "new" and out["stats"]["datedCandidates"] == 2
    # The looked-up dates are shown under the videos too (listings come without one).
    by_id = {i["url"].rsplit("=", 1)[1]: i for i in out["items"]}
    assert by_id["new"]["uploadedEpochMs"] == dates["https://www.youtube.com/watch?v=new"]
    assert len(by_id["new"]["uploadedText"]) == 10  # ISO yyyy-mm-dd


def test_mmr_spreads_similar_videos():
    e = embedder()
    titles = ["F1 Monaco grand prix", "F1 Las Vegas grand prix", "Lofi chill beats"]
    vecs = e.embed(titles)
    order = ml.mmr_order(np.array([1.0, 0.95, 0.9]), vecs, lam=0.3)
    assert order == [0, 2, 1]   # the lofi video jumps ahead of the second, near-identical F1 one


def test_detect_language():
    d = ml.detect_language
    assert (d("Minecraft: How to build a castle"), d("Les trous noirs expliqués simplement"),
            d("الثقوب السوداء - وثائقي"), d("Idir - A vava inouva"), d("lofi hip hop radio")) == \
           ("EN", "FR", "AR", "KAB", None)
