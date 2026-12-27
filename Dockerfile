# ONE image with everything: PostgreSQL + customer service + loan service + web front.
# Build:  docker build -t swarnakhata/all:1 .      Run: docker run -d -p 8080:8080 -v swarna-data:/data swarnakhata/all:1

FROM maven:3.9-eclipse-temurin-17 AS kyc
WORKDIR /w
COPY customer-kyc-service/pom.xml .
RUN mvn -q -B dependency:go-offline
COPY customer-kyc-service/src src
RUN mvn -q -B package -DskipTests

FROM maven:3.9-eclipse-temurin-17 AS loan
WORKDIR /w
COPY gold-loan-service/pom.xml .
RUN mvn -q -B dependency:go-offline
COPY gold-loan-service/src src
RUN mvn -q -B package -DskipTests

FROM caddy:2-alpine AS caddybin

FROM postgres:16-bookworm
RUN apt-get update \
 && apt-get install -y --no-install-recommends openjdk-17-jre-headless supervisor ca-certificates \
 && rm -rf /var/lib/apt/lists/*
COPY --from=caddybin /usr/bin/caddy /usr/bin/caddy
COPY --from=kyc  /w/target/*.jar /app/kyc.jar
COPY --from=loan /w/target/*.jar /app/loan.jar
COPY single/Caddyfile /etc/caddy/Caddyfile
COPY single/supervisord.conf /etc/supervisor/conf.d/app.conf
COPY single/entrypoint.sh /entrypoint.sh
COPY single/merge.sh single/merge.sql /merge/
RUN sed -i 's/\r$//' /entrypoint.sh /merge/merge.sh /merge/merge.sql /etc/caddy/Caddyfile /etc/supervisor/conf.d/app.conf && chmod +x /entrypoint.sh /merge/merge.sh
ENV XDG_DATA_HOME=/data/caddy XDG_CONFIG_HOME=/data/caddy
EXPOSE 8080
VOLUME /data
ENTRYPOINT ["/entrypoint.sh"]
