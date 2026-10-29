FROM eclipse-temurin:25-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY app/build/libs/app.jar app.jar

# Create dedicated unprivileged runtime user.
RUN useradd --system --no-create-home --uid 10001 appuser \
    && chown appuser:appuser /app
USER appuser

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
