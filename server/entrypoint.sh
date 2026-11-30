#!/bin/sh
# Get the newest yt-dlp on every start (YouTube fixes ship there first), then serve.
if [ "${BIPPLAY_AUTO_UPDATE:-true}" = "true" ]; then
  pip install --no-cache-dir -q -U "yt-dlp[default]" || echo "yt-dlp update failed, using installed version"
fi
exec uvicorn bipplay_server.main:app --host 0.0.0.0 --port 8787 --no-server-header --proxy-headers
