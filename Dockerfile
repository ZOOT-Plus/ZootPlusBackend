FROM docker.io/bellsoft/liberica-openjre-alpine-musl:25
WORKDIR /app
COPY build/install/zoot-plus-backend/ ./
EXPOSE 8848
ENTRYPOINT ["/app/bin/zoot-plus-backend", "--server.address=0.0.0.0"]
CMD ["--spring.profiles.active=prod"]
