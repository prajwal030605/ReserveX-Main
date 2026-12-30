# Build context is api/. The wrapper verifies its Maven distribution before use.
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /build
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY src/main/ src/main/
RUN ./mvnw -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-noble@sha256:24993b031606539deb2743c4623a63285995177fcabbf8f99378a241dddab5f7
WORKDIR /app
COPY --from=build /build/target/reservex-api-*.jar /app/api.jar
COPY supabase-ca.crt /app/supabase-ca.crt
USER 10001:10001
# Keep room for the VM, thread stacks, native libraries and buffers on a 512 MiB instance.
ENTRYPOINT ["java", "-Xmx224m", "-XX:MaxDirectMemorySize=64m", "-XX:+UseSerialGC", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/api.jar", "--spring.profiles.active=portfolio"]
