# Test environment

## Commands

- Unit and slice tests: `mvn -B test`.
- Full CI profile (unit + slice + Testcontainers integration tests): `mvn -B clean verify -Pci`. Failures are never ignored.
- Frontend (from the frontend repo): `npx ng test --watch=false --browsers=ChromeHeadless --no-progress` and
  `npx ng build --configuration production`.

## Docker and Testcontainers

Integration tests (`*IT`) start `postgres:17-alpine` with Testcontainers 1.21.3. Its bundled docker-java client negotiates an old
Docker API version that recent Docker Engines (29+) reject (`Could not find a valid Docker environment`).

`src/test/resources/docker-java.properties` pins `api.version=1.44` for the test client only:

- It lives in `src/test/resources`, so it is never packaged and no production configuration is touched.
- Verified effective: with the file removed the same integration test fails with that error; with the file present it passes.
- Supported Docker Engine: **25.0 or newer** (API 1.44 or higher). Verified locally with Docker Engine 29.7.2 (API 1.55).
  GitHub-hosted `ubuntu-latest` runners ship a Docker Engine newer than 25.
- Override without editing the file: `-DargLine="-Dapi.version=<x.y>"` or `DOCKER_API_VERSION=<x.y>`; both take precedence
  (verified: an invalid `-Dapi.version` makes the environment check fail).
- Machine-specific settings (for example a non-default socket such as Docker Desktop's `~/.docker/run/docker.sock`) are NOT part of the
  repository. Set them in your shell: `DOCKER_HOST=unix://<socket>` and `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.
- When Testcontainers is upgraded to a release that negotiates the API itself, the file can be deleted.

## Fixture rules for integration tests

- Bind typed JDBC parameters: `LocalDate` for `date` columns and `BigDecimal` (or numeric literals) for `numeric` columns. pgjdbc rejects
  `setString` into those columns; do not add `stringtype=unspecified` to the container URL, it hides the problem.
- Fill every mandatory column of the current schema (for example `debt_payments.capital_amount`, `sub_budgets.debt_id` for
  `DEBT_DERIVED` rows).
- Rejection tests must assert the specific constraint that blocks the operation
  (`SqlConstraintAssertions.violatesConstraint("<constraint name>")`), so they cannot pass because of an unrelated failure.
