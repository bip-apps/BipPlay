"""Engine rules packs: the server keeps only genuine, newer, unexpired packs and serves them at /rules.
Every key here is a throwaway test key, never the real signing key."""
import base64
import json
import os
import secrets
import sys

import pytest
from Cryptodome.Signature import eddsa

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_RULES"] = "false"  # no network in tests
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import rules  # noqa: E402

NOW = 1_796_000_000.0  # 2026-11-28
SEED = secrets.token_bytes(32)
KEY = eddsa.import_private_key(SEED)
PUB = KEY.public_key().export_key(format="raw").hex()
AUTH = {"Authorization": "Bearer " + "t" * 32}


def pack(seq=5, issued="2026-11-01T00:00:00Z", expires="2027-03-01T00:00:00Z", key=KEY, fmt=1, tamper=False):
    payload = {"format": fmt, "sequence": seq, "issued": issued, "expires": expires, "politeness": {},
               "ways": [{"id": "visionos", "label": "Apple Vision Pro app", "clientName": "VISIONOS",
                         "clientVersion": "1.04", "clientId": "101", "userAgent": "ua", "accept": ["direct"]}]}
    data = json.dumps(payload, separators=(",", ":")).encode()
    sig = eddsa.new(key, "rfc8032").sign(data)
    if tamper:
        data = data.replace(b"1.04", b"9.99")
    return json.dumps({"format": 1, "payload": base64.b64encode(data).decode(),
                       "signature": base64.b64encode(sig).decode()})


def check(text, **kw):
    return rules.verify(text, NOW, signer_hex=PUB, **kw)


def test_good_pack_is_accepted():
    assert check(pack())["sequence"] == 5


@pytest.mark.parametrize("text, reason", [
    (pack(tamper=True), "bad-signature"),
    (pack(key=eddsa.import_private_key(secrets.token_bytes(32))), "bad-signature"),
    (pack(expires="2026-11-20T00:00:00Z"), "expired"),
    (pack(issued="2026-12-30T00:00:00Z"), "not-yet-valid"),
    (pack(fmt=2), "wrong-format"),
    ("{not json", "malformed"),
    ('{"format": 1, "payload": "@@", "signature": "x"}', "malformed"),
    ("x" * (rules.MAX_BYTES + 1), "too-large"),
])
def test_bad_packs_are_refused(text, reason):
    with pytest.raises(rules.PackError) as e:
        check(text)
    assert e.value.reason == reason


def test_no_rollback():
    with pytest.raises(rules.PackError) as e:
        check(pack(seq=4), min_sequence=5)
    assert e.value.reason == "not-newer"
    with pytest.raises(rules.PackError):
        check(pack(seq=5), min_sequence=5)
    assert check(pack(seq=5), min_sequence=5, allow_same=True)["sequence"] == 5


def test_real_signer_is_not_the_test_key():
    with pytest.raises(rules.PackError) as e:
        rules.verify(pack(), NOW)  # the built-in public key: a test key's pack is refused
    assert e.value.reason == "bad-signature"


def _store(tmp_path, served):
    return rules.RuleStore(str(tmp_path / "rules" / "pack.json"), url="https://example.invalid/pack.json",
                           fetch=lambda url: served[0], clock=lambda: NOW, signer_hex=PUB)


def test_store_keeps_last_good_pack_and_refreshes_daily(tmp_path):
    served = [pack(seq=5).encode()]
    store = _store(tmp_path, served)
    assert store.current() is None
    assert store.refresh_if_due() is True
    assert store.sequence == 5 and store.current()["format"] == 1
    # Within a day: not fetched again.
    served[0] = pack(seq=6).encode()
    assert store.refresh_if_due() is False and store.sequence == 5
    # Next day: a forged pack is refused, the good one stays.
    store.checked_at -= rules.REFRESH_S
    served[0] = pack(seq=7, tamper=True).encode()
    assert store.refresh_if_due() is False and store.sequence == 5 and store.problem == "bad-signature"
    # An older one is ignored quietly (no rollback); a newer genuine one replaces it.
    assert store.offer(pack(seq=3)) is False and store.problem is None
    assert store.offer(pack(seq=8)) is True and store.sequence == 8
    # It survives a restart (file checked again).
    assert _store(tmp_path, [None]).sequence == 8


def test_store_survives_network_errors_and_missing_pack(tmp_path):
    def boom(url):
        raise OSError("offline")
    store = rules.RuleStore(str(tmp_path / "p.json"), fetch=boom, clock=lambda: NOW, signer_hex=PUB)
    assert store.refresh_if_due() is False and store.current() is None
    store2 = _store(tmp_path, [None])
    assert store2.refresh_if_due() is False and store2.ok_at == NOW


def test_endpoint_serves_the_pack(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main
    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    assert c.get("/rules").status_code == 401
    assert c.get("/rules", headers=AUTH).json()["pack"] is None
    store = _store(tmp_path, [pack(seq=9).encode()])
    store.refresh_if_due()
    monkeypatch.setattr(main, "rule_store", store)
    body = c.get("/rules", headers=AUTH).json()
    assert body["status"]["sequence"] == 9
    assert check(json.dumps(body["pack"]))["sequence"] == 9  # the phone's check passes on what it gets
