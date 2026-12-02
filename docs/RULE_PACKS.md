# Engine rules packs

BipPlay's own engine (see [ENGINES.md](ENGINES.md)) can be kept working without an app update by a
small **signed rules pack**. A pack is **data only**: it can only choose among things the app's code
already does. It contains no code, no scripts, no web addresses to open and no patterns to run.

## Where it comes from

- **With a home server:** the server fetches the newest pack once a day (`BIPPLAY_RULES_URL`, by
  default the `rules` branch of this repository: `https://raw.githubusercontent.com/bip-apps/BipPlay/rules/pack.json`),
  checks it, and serves it to your phones and TVs at `GET /rules`. Each device checks it again.
  `BIPPLAY_RULES=false` turns the server's daily fetch off.
- **Without a home server:** the app fetches the same file at most once a day (Settings → Video engines →
  "Check for engine rules online", on by default; GitHub sees your IP address, like any download).

If no pack is available, or a pack is refused, the rules built into the app are used. They always work.

## The file

```json
{"format": 1, "payload": "<base64 of the payload JSON bytes>", "signature": "<base64 Ed25519 signature>"}
```

The signature (Ed25519, RFC 8032) covers the payload's exact bytes. The public key, built into the apps
(`RulePacks.SIGNER_HEX`) and the server (`rules.py`, `SIGNER_HEX`), is:

```
bd968599d3ee615416ea8b8614fe84bdbd7d251a4ae208d3f77ed1cf37fa74f5
```

The payload:

| Field | Meaning |
|---|---|
| `format` | `1` (anything else is refused) |
| `sequence` | grows with every pack; a device refuses a pack that is not newer than the one it has (no rollback) |
| `issued`, `expires` | UTC times (`2026-12-02T10:00:00Z`); expired packs are refused, at most 400 days of validity |
| `politeness` | `minGapMs`, `maxParallel`, `maxWaysPerVideo`, `wayTripAfter`, `wayRestMinutes`; the app clamps them to limits compiled into it (never closer than 250 ms apart, never more than 2 requests at a time, at most 3 ways per video) |
| `ways` | 1 to 8 "ways in", tried in this order |

Each way in: `id`, `label`, `clientName`, `clientVersion`, `clientId`, `userAgent`, optional `apiKey`
(a public, static key), `context` (only `deviceMake`, `deviceModel`, `osName`, `osVersion`,
`androidSdkVersion`, `platform`), `accept` (`"direct"`: formats with a plain `url`; `"hls"`: the HLS
manifest) and `enabled` (`false` switches that way off). Unknown fields make the whole pack invalid.

Whatever a pack says, the app's own code never descrambles stream addresses (formats with a
`signatureCipher` are skipped), never runs the service's player script, never sends proof-of-origin
tokens, never handles DRM and never uses accounts or cookies.

## Checking a pack yourself

With Python and `pycryptodomex`:

```python
import base64, json
from Cryptodome.Signature import eddsa
env = json.load(open("pack.json"))
key = eddsa.import_public_key(bytes.fromhex("bd968599d3ee615416ea8b8614fe84bdbd7d251a4ae208d3f77ed1cf37fa74f5"))
eddsa.new(key, "rfc8032").verify(base64.b64decode(env["payload"]), base64.b64decode(env["signature"]))
print(json.loads(base64.b64decode(env["payload"])))  # raises above if the signature does not match
```
