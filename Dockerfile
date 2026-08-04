# Stage 1: Build
FROM maven:3.9-eclipse-temurin-25 AS builder

WORKDIR /build

# Cache dependencies
COPY pom.xml .
RUN mvn dependency:go-offline -q || true

# Build application
COPY src ./src
RUN mvn clean package -q -DskipTests

# Stage 2: Runtime
FROM eclipse-temurin:25-jre

WORKDIR /app

# Non-root user for security
RUN groupadd -g 1000 appuser && useradd -u 1000 -g appuser -s /bin/sh appuser

COPY --from=builder --chown=appuser:appuser /build/target/generic-query-mcp-server-*.jar app.jar

USER appuser

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
