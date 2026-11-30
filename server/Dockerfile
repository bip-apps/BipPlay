FROM python:3.12-slim

# Deno: JavaScript runtime yt-dlp needs to solve YouTube's player challenges.
COPY --from=denoland/deno:bin /deno /usr/local/bin/deno

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PATH="/opt/venv/bin:$PATH" \
    BIPPLAY_DATA=/data

# Unprivileged user; it owns the virtualenv so yt-dlp can update itself.
RUN useradd --create-home --uid 10001 bipplay \
 && python -m venv /opt/venv \
 && mkdir -p /data \
 && chown -R bipplay:bipplay /opt/venv /data

USER bipplay
WORKDIR /app

COPY --chown=bipplay:bipplay requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY --chown=bipplay:bipplay bipplay_server ./bipplay_server
COPY --chown=bipplay:bipplay entrypoint.sh .

EXPOSE 8787
HEALTHCHECK --interval=5m --timeout=10s CMD python -c "import urllib.request,os;r=urllib.request.Request('http://127.0.0.1:8787/health',headers={'Authorization':'Bearer '+os.environ['BIPPLAY_TOKEN']});urllib.request.urlopen(r,timeout=5)"
ENTRYPOINT ["sh", "/app/entrypoint.sh"]
