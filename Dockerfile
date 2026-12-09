# 모듈 하나를 빌드한다: docker build --build-arg MODULE=data-service .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
ARG MODULE
RUN --mount=type=cache,target=/root/.gradle ./gradlew :${MODULE}:bootJar --no-daemon -q

FROM eclipse-temurin:21-jre
ARG MODULE
COPY --from=build /src/${MODULE}/build/libs/*.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
