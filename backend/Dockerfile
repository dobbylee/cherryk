FROM eclipse-temurin:25-jdk AS build

WORKDIR /workspace
COPY gradle gradle
COPY gradlew gradlew
COPY gradlew.bat gradlew.bat
COPY settings.gradle.kts settings.gradle.kts
COPY build.gradle.kts build.gradle.kts
RUN ./gradlew --no-daemon dependencies

COPY src src
RUN ./gradlew --no-daemon bootJar

FROM eclipse-temurin:25-jre

RUN useradd --create-home --uid 10001 cherryk
USER 10001
WORKDIR /app

COPY --from=build /workspace/build/libs/cherryk-backend-0.1.0-SNAPSHOT.jar app.jar

# Last, so a new commit does not invalidate the cached layers above.
ARG SENTRY_RELEASE=""
ARG SENTRY_ENVIRONMENT=""
ENV SENTRY_RELEASE=$SENTRY_RELEASE \
    SENTRY_ENVIRONMENT=$SENTRY_ENVIRONMENT

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
