# stage 1: download dependencies, run unit tests, and build the spring boot jar
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /app

# copy pom first so source changes reuse the cached dependency layer
COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src ./src
# compiles, runs all unit tests, and packages the executable jar
RUN mvn -B package

# stage 2: minimal jre runtime image
FROM eclipse-temurin:25-jre AS runtime
WORKDIR /app

# curl is used by the docker compose healthcheck
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*

COPY --from=build /app/target/skill-scraper-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
