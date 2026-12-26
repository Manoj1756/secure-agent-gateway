# Build stage
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

# Runtime stage
FROM eclipse-temurin:17-jre
WORKDIR /app
RUN useradd --system --no-create-home gateway
COPY --from=build /build/target/secure-agent-gateway-*.jar app.jar
USER gateway
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
