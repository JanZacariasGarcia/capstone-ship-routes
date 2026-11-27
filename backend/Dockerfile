# Builds and runs the API. Render can host it from this file later; nothing is deployed yet.
#   docker build -t ship-routes-api backend
#   docker run --rm -p 8080:8080 -e GFW_TOKEN=... ship-routes-api

FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -q -DskipTests package

FROM eclipse-temurin:21-jre-noble
WORKDIR /app
RUN useradd --system --uid 10001 app && mkdir -p /app/cache && chown app /app/cache
COPY --from=build /src/target/ship-routes-api.jar app.jar
USER app
# Render's free disk is wiped on restart, so this cache only lives as long as the container.
ENV PORT=8080 \
    CACHE_DIR=/app/cache \
    JAVA_OPTS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
