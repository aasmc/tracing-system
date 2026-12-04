FROM python:3.12.8-alpine3.21
WORKDIR /app
COPY deploy/demo/load-generator/load_generator.py /app/load_generator.py
RUN addgroup -S -g 10001 tcs && adduser -S -D -H -u 10001 -G tcs tcs
USER 10001:10001
ENTRYPOINT ["python", "/app/load_generator.py"]
