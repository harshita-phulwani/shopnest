FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 shopnest && mkdir /audit-export && chown shopnest /audit-export
USER shopnest
WORKDIR /app
COPY --from=build /src/target/shopnest-backend.jar app.jar
ENV AUDIT_EXPORT_DIR=/audit-export
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "app.jar"]
