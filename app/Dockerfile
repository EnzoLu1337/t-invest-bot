FROM eclipse-temurin:25-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Create dedicated unprivileged runtime user before copying the application artifact.
RUN useradd --system --no-create-home --uid 10001 appuser

WORKDIR /app
COPY app/build/libs/app.jar app.jar

USER appuser

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
