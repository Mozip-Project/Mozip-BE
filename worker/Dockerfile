FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends webp && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY worker/build/libs/app.jar app.jar

ENTRYPOINT ["java", "-jar", "app.jar"]
