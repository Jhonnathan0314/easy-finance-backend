FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace

COPY pom.xml .
RUN mvn -B -DskipTests dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app

# Cliente de PostgreSQL (pg_dump) para el respaldo completo. MISMA versión mayor que la base (postgres:17).
# Repositorio oficial PGDG con la clave verificada por huella; solo se instala el cliente, sin recomendados, y se limpian las cachés.
ARG PG_CLIENT_MAJOR=17
RUN set -eux; \
    apt-get update; \
    apt-get install -y --no-install-recommends ca-certificates curl gnupg; \
    curl -fsSL https://www.postgresql.org/media/keys/ACCC4CF8.asc -o /tmp/pgdg.asc; \
    gpg --show-keys --with-colons /tmp/pgdg.asc | grep -q '^fpr:::::::::B97B0AFCAA1A47F044F244A07FCC7D46ACCC4CF8:'; \
    gpg --dearmor -o /usr/share/keyrings/pgdg.gpg /tmp/pgdg.asc; \
    echo "deb [signed-by=/usr/share/keyrings/pgdg.gpg] https://apt.postgresql.org/pub/repos/apt $(. /etc/os-release && echo "$VERSION_CODENAME")-pgdg main" > /etc/apt/sources.list.d/pgdg.list; \
    apt-get update; \
    apt-get install -y --no-install-recommends "postgresql-client-${PG_CLIENT_MAJOR}"; \
    apt-get purge -y --auto-remove curl gnupg; \
    rm -rf /var/lib/apt/lists/* /tmp/pgdg.asc; \
    pg_dump --version

RUN groupadd --system easyfinance \
    && useradd --system --gid easyfinance --home-dir /app --shell /usr/sbin/nologin easyfinance

COPY --from=build --chown=easyfinance:easyfinance /workspace/target/easy-finance-backend-*.jar app.jar

USER easyfinance

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
