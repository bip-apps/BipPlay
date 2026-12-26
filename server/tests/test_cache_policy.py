from bipplay_server.cache_policy import RECENT_MS, profile_candidates
from bipplay_server.series import SeriesFinder

NOW = 1_800_000_000_000
A, B, C, D, E, F, G = ("a"*11, "b"*11, "c"*11, "d"*11, "e"*11, "f"*11, "g"*11)


def url(vid):
    return "https://www.youtube.com/watch?v=" + vid


def video(vid, episode, season=1, channel="Studio", channel_url="/channel/UCsample"):
    return {"url": url(vid), "title": f"River Stories S{season} EP{episode}",
            "uploader": channel, "uploaderUrl": channel_url, "durationSec": 600}


def history(item, pos=600_000, updated=NOW):
    return {**item, "durationMs": 600_000, "positionMs": pos, "updatedAt": updated}


def plan(h, likes, feed, speculative=0, search=lambda q, n: []):
    items, finished = profile_candidates(h, likes, feed, SeriesFinder(search), NOW, speculative)
    return [i["url"] for i in items], finished


def test_generic_is_suggestion_only():
    feed = [video(B, 2)]
    assert plan({}, {}, feed) == ([], set())
    assert plan({}, {}, feed, speculative=1)[0] == [url(B)]


def test_one_verified_next_episode():
    h = {url(A): history(video(A, 1))}
    feed = [video(D, 2, channel="Other", channel_url="/channel/UCother"),
            video(E, 1, season=2), video(B, 2), video(C, 3)]
    assert plan(h, {}, feed) == ([url(B)], {A})
    assert plan(h, {}, feed[:2]) == ([], {A})
    assert plan(h, {}, [], search=lambda q, n: feed)[0] == [url(B)]


def test_like_or_multiple_completed_episodes_prepare_two():
    h = {url(A): history(video(A, 1))}
    feed = [video(B, 2), video(C, 3), video(D, 4)]
    assert plan(h, {url(A): {"rating": 1}}, feed)[0] == [url(B), url(C)]
    assert plan(h, {url(A): {"rating": 0}}, feed)[0] == [url(B)]
    h[url(B)] = history(video(B, 2))
    assert plan(h, {}, feed)[0] == [url(C), url(D)]


def test_unfinished_recent_resume_and_dislike_alias():
    h = {url(A): history(video(A, 1), 120_000),
         url(B): history(video(B, 2), 240_000, NOW-1000),
         url(C): history(video(C, 3), 10_000),
         url(D): history(video(D, 4), 200_000, NOW-RECENT_MS-1)}
    assert plan(h, {}, [video(E, 5)])[0] == [url(A), url(B)]
    assert plan(h, {"https://youtu.be/"+A: {"rating": -1}}, [])[0] == [url(B)]


def test_explicit_like_without_history_and_completed_alias():
    h = {"https://youtu.be/"+B: history(video(B, 2), 600_000, NOW-RECENT_MS-1)}
    likes = {url(A): {**video(A, 1), "updatedAt": NOW, "rating": 1}}
    assert plan(h, likes, [video(B, 2), video(C, 3)]) == ([], {B})


def test_no_stale_or_short_or_live_downloads():
    old = {url(A): history(video(A, 1), updated=NOW-RECENT_MS-1)}
    assert plan(old, {}, [video(B, 2)])[0] == []
    recent = {url(A): history(video(A, 1))}
    assert plan(recent, {}, [{**video(B, 2), "isLive": True}, {**video(C, 2), "durationSec": 20}])[0] == []


def test_household_cleanup_protects_another_profile_and_reservations():
    from bipplay_server.cache_policy import finished_for_cleanup
    first = {url(A): history(video(A, 1))}
    second = {url(A): history(video(A, 1), 120_000)}
    assert finished_for_cleanup({"first": first, "second": second}, {}) == set()
    assert finished_for_cleanup({"first": first, "second": {}}, {A: {"second"}}) == set()
    assert finished_for_cleanup({"first": first, "second": {}}, {}) == {A}
    assert finished_for_cleanup({"first": first, "second": first}, {A: {"second"}}) == {A}


def test_new_resume_alias_overrides_old_completed_position():
    from bipplay_server.cache_policy import playback_states
    h = {url(A): history(video(A, 1), updated=NOW-10),
         "https://youtu.be/"+A: history(video(A, 1), pos=80_000)}
    assert playback_states(h) == (set(), {A})
