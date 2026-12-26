# Your own BipPlay home server — step by step

BipPlay is a free, open-source video app for Android phones and TVs.
It works on its own on your phone and TV. Your own small home server adds the extras:

- your subscriptions, history and likes **synced** between all your devices
- **"For you"**: a feed prepared at home from what your family likes
- **family profiles** and a **safer kids mode** (every video checked at home, "Ask a parent", time limits, bedtime)
- **send a video from the phone to the TV**, and use the phone as a remote
- **instant play**: what you'll likely watch next is downloaded at night, if you turn it on
  (`BIPPLAY_PREFETCH=true` in `.env`; off by default). (Keeps copies for your household only, where your country's law allows private copies.)
- a **backup engine** when YouTube changes something

Everything stays in your home. Nobody else (not even the BipPlay developers) can see or reach your server.

Plan about **45 minutes** the first time. You don't need to be an expert: copy and paste the commands.

---

## What you need

| | |
|---|---|
| A computer that stays on | Any 64-bit Linux machine: an old PC or laptop, a mini-PC, or a Raspberry Pi 5. Ubuntu 22.04 or newer is the easiest. |
| Memory | **4 GB** at least (8 GB is better: the kids checks use small AI models). |
| Disk | **50 GB** free (8 GB of it by default for "instant play" downloads; you can lower that). |
| Internet | The normal home connection. Nothing is opened to the internet. |
| A free **Tailscale** account | The private, encrypted link between your phones/TVs and the server (free for families). |

---

## Step 1 — Install Docker on the server

On the server, open a terminal and run:

```bash
curl -fsSL https://get.docker.com | sh
sudo usermod -aG docker $USER
```

Log out and back in (or restart), then check it works:

```bash
docker run --rm hello-world
```

You should see "Hello from Docker!".

## Step 2 — Put the BipPlay server on it

```bash
sudo apt-get install -y git
git clone https://github.com/bip-apps/BipPlay.git
cd BipPlay/server
```

## Step 3 — Your settings and your secret key

```bash
cp .env.example .env
echo "BIPPLAY_TOKEN=$(openssl rand -hex 32)" >> .env
nano .env
```

In the editor, set **`TZ`** to your time zone (for example `Europe/Paris` or `America/New_York`): kids' bedtime
and the night downloads use it. Save with `Ctrl+O`, `Enter`, then quit with `Ctrl+X`.

> The `BIPPLAY_TOKEN` line is the server's secret key. Never share it or post it anywhere. You will never type it:
> phones and TVs get it by scanning a QR code (step 6).

## Step 4 — Start the server

```bash
docker compose up -d --build
```

The first start takes 5–15 minutes (it downloads and builds everything). Then check it:

```bash
docker compose logs --tail=30
```

You should see `Application startup complete.` The server now listens **only on the machine itself**
(`127.0.0.1:8787`): nothing on your network or the internet can reach it yet. That's on purpose.

## Step 5 — A private, secure link with Tailscale

Tailscale gives the server a private address with a real HTTPS certificate, reachable only by **your own devices**,
at home and away.

1. Create a free account at **tailscale.com** (with your Google, Microsoft or Apple account).
2. In the Tailscale admin page: **DNS** → turn on **MagicDNS** and **HTTPS Certificates**.
3. On the server:

   ```bash
   curl -fsSL https://tailscale.com/install.sh | sh
   sudo tailscale up
   ```

   Open the link it prints and sign in with the same account.
4. Publish BipPlay on your private network only:

   ```bash
   sudo tailscale serve --bg 8787
   tailscale serve status
   ```

   It shows your server's private address, like `https://myserver.tail1234.ts.net`. Write it down: that's
   **your server address**.
5. Install **Tailscale** on every phone and TV that will use BipPlay (Play Store / Amazon Appstore), and sign in with the
   same account.

## Step 6 — Connect your phone

1. Install BipPlay on the phone (from the BipPlay releases page) and open it once.
2. On the server, show the connection QR code (use your address from step 5):

   ```bash
   docker exec -it bipplay-server python -m bipplay_server.pairing https://myserver.tail1234.ts.net
   ```

3. Scan the QR code with the **phone's camera** (or BipPlay → **Settings** → **Scan QR code**) and open the link: BipPlay
   asks **"Connect to your home server?"** → **Connect**.

The code works once and only for 10 minutes; run the command again for each new device.

## Step 7 — Connect a TV (Fire TV)

1. Install BipPlay on the TV (the **Downloader** app, then the BipPlay releases page), and Tailscale.
2. Run the command of step 6 again: under the QR code it also prints an **8-letter code** (`token ABCD-EFGH`).
3. On the TV: BipPlay → **Settings** → **Home server**: in **Server address** type your address from step 5, and in
   **Token** type the 8-letter code. Save.

## Step 8 — Your family

On the phone: BipPlay → **Settings** → **Family**.

- Add a **profile** for each person. For a child, choose **Kid**, their **age**, and if you want a **daily time limit** and **bedtime**.
- Set a **parent PIN**: it protects the grown-ups' profiles, the settings and the kids' requests.
- To add another family member's phone: Family → **Invite** needs a family web page (advanced; you can skip it). The
  simple way is the QR code of step 6, then pick their profile.

That's it: BipPlay now syncs, prepares "For you", checks the kids' videos at home, and the phone can send videos to the TV.

---

## Every day

Nothing to do. The server updates its YouTube engine by itself every day.

## Updating the server

```bash
cd BipPlay/server
git pull
docker compose up -d --build
```

Your `.env` and your data (in the Docker volume) are kept.

## Backing up

Everything (profiles, history, settings) is in the Docker volume `bipplay-server_bipplay-data`. To save it:

```bash
docker run --rm -v bipplay-server_bipplay-data:/data -v "$PWD":/backup alpine tar czf /backup/bipplay-backup.tgz -C /data .
```

## If something doesn't work

| Problem | What to check |
|---|---|
| The phone says it can't reach the server | Tailscale is on, on both the phone and the server (`tailscale status`). |
| `docker compose logs` shows an error about `BIPPLAY_TOKEN` | Step 3: the `.env` file must have a `BIPPLAY_TOKEN=` line with a long value. |
| Videos fail to load | Wait a day (the YouTube engine updates daily) or restart: `docker compose restart`. |
| The QR code link doesn't open BipPlay | Open BipPlay once first, then scan again. |

## Privacy

- Your server is reachable **only** through your own Tailscale network. Port 8787 is never opened on your router.
- No accounts, ads, trackers or analytics. Your viewing history never leaves your home.
- The server talks only to YouTube (to fetch videos) and, once a day, to the Python package index (to update the
  YouTube engine).
