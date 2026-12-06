FROM python:3.12.8-alpine3.21
WORKDIR /app
COPY deploy/demo/verify/verifier.py /app/verifier.py
COPY deploy/demo/settings-init/settings_init.py /app/settings_init.py
RUN addgroup -S -g 10001 tcs && adduser -S -D -H -u 10001 -G tcs tcs
USER 10001:10001
ENTRYPOINT ["python", "/app/settings_init.py"]
