FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src src
RUN mvn -B -ntp package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN mkdir /index && chown 10001:10001 /index
COPY --from=build /build/target/lib/ lib/
COPY --from=build /build/target/search.jar .
USER 10001:10001
ENV PORT=8080 BIND=0.0.0.0 DATA_DIR=/index
EXPOSE 8080
HEALTHCHECK --interval=5s --timeout=3s --start-period=15s --retries=6 \
  CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /health HTTP/1.0\r\n\r\n" >&3 && read -r line <&3 && [[ "$line" == *" 200 "* ]]'
ENTRYPOINT ["java", "-Xmx512m", "-jar", "search.jar"]
