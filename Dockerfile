FROM docker.io/bellsoft/liberica-openjre-alpine-musl:25 AS runner
WORKDIR /app
COPY ./build/libs/ZootPlusBackend*.jar /app/app.jar
EXPOSE 7000-9000
ENTRYPOINT ["java", "-jar", "app.jar"]
