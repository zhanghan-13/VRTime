FROM python:3.12-slim

WORKDIR /app
COPY vrtime_server.py leaderboard.py share_qr.py qr_encoder.py ./
COPY web ./web

ENV VRTIME_HOST=0.0.0.0 \
    VRTIME_PORT=8787 \
    VRTIME_DB_PATH=/data/vrtime.db \
    VRTIME_ALLOW_REGISTRATION=0 \
    VRTIME_ENABLE_DISCOVERY=0 \
    VRTIME_AUTO_PCVR_WATCH=0 \
    VRTIME_TZ_OFFSET_MINUTES=480

VOLUME ["/data"]
EXPOSE 8787

CMD ["python3", "vrtime_server.py"]
