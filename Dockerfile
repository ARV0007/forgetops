# The app as an image. Build the jar first (./mvnw package): the tests have run on exactly the file that goes in here.
FROM eclipse-temurin:21-jre-noble AS unpack
WORKDIR /unpack
COPY target/forgetops-0.0.1-SNAPSHOT.jar app.jar
# Libraries and our own code become separate layers: a code change uploads a few MB, not everything.
RUN java -Djarmode=tools -jar app.jar extract --layers --destination out

FROM eclipse-temurin:21-jre-noble
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin forgetops
WORKDIR /app
COPY --from=unpack /unpack/out/dependencies/ ./
COPY --from=unpack /unpack/out/spring-boot-loader/ ./
COPY --from=unpack /unpack/out/snapshot-dependencies/ ./
COPY --from=unpack /unpack/out/application/ ./
USER 10001
EXPOSE 8085
# Take memory according to the container's limit, and stop completely when it runs out (Kubernetes starts a new one).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "app.jar"]
