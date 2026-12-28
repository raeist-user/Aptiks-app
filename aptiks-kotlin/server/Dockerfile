FROM gradle:8.14-jdk21 AS build
WORKDIR /src
COPY . .
RUN gradle --no-daemon installDist

FROM eclipse-temurin:21-jre
COPY --from=build /src/build/install/aptiks-server /app
ENV JAVA_OPTS="-Xms64m -Xmx300m -XX:+UseSerialGC"
CMD ["/app/bin/aptiks-server"]
