import os
import sys

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import pairing  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}


def test_codes_work_once_and_expire(tmp_path):
    now = [1000.0]
    codes = pairing.PairingCodes(str(tmp_path / "p.json"), clock=lambda: now[0])
    code, ttl = codes.create()
    assert len(code) == 8 and set(code) <= set(pairing.ALPHABET) and ttl == 600
    assert code not in (tmp_path / "p.json").read_text()  # only hashes are stored
    assert codes.redeem(pairing.pretty(code).lower())     # dash / case don't matter
    assert not codes.redeem(code)                         # once
    late, _ = codes.create()
    now[0] += 601
    assert not codes.redeem(late)                         # expired
    # Shared through the file (terminal command + server).
    c2, _ = codes.create()
    assert pairing.PairingCodes(str(tmp_path / "p.json"), clock=lambda: now[0]).redeem(c2)


def test_many_wrong_tries_lock_pairing(tmp_path):
    codes = pairing.PairingCodes(str(tmp_path / "p.json"))
    good, _ = codes.create()
    for _ in range(pairing.LOCK_AFTER_FAILURES):
        assert not codes.redeem("AAAAAAAA")
    assert not codes.redeem(good)  # locked, even the right code


def test_pair_endpoints(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    assert c.post("/pair/code").status_code == 401
    r = c.post("/pair/code", headers=AUTH).json()
    assert len(r["code"]) == 8 and r["display"][4] == "-"
    assert c.post("/pair", json={"code": "WRONGCOD"}).status_code == 403
    got = c.post("/pair", json={"code": r["display"]})
    assert got.status_code == 200 and got.json()["token"] == "t" * 32
    assert c.post("/pair", json={"code": r["code"]}).status_code == 403  # used
    assert c.post("/pair", content=b"not json").status_code == 403
    page = c.get("/pair")
    assert page.status_code == 200 and "intent://pair?" in page.text and "t" * 32 not in page.text


def test_terminal_command_prints_a_code(tmp_path, monkeypatch, capsys):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    assert pairing.main(["x", "https://home.example.ts.net"]) == 0
    out = capsys.readouterr().out
    assert "https://home.example.ts.net/pair#c=" in out
    assert pairing.main(["x", "http://insecure"]) == 2
