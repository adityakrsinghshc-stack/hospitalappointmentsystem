FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build

COPY pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY src/ ./src/
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app

ENV BIND_ADDRESS=0.0.0.0 \
    PORT=10000 \
    JAVA_TOOL_OPTIONS="-XX:+UseSerialGC -XX:MaxRAMPercentage=55 -XX:ActiveProcessorCount=2"

COPY --from=build --chown=10001:10001 /build/target/hospital-appointment-system-1.0.0.jar ./hospital.jar
RUN mkdir -p /app/data && chown 10001:10001 /app/data
USER 10001:10001
EXPOSE 10000

ENTRYPOINT ["java", "-jar", "/app/hospital.jar"]
