# Decisions

- Modular monolith: one deployable app with clear module boundaries, chosen over microservices because I'm building solo and want simplicity.
- Money is stored as NUMERIC in the database and BigDecimal in Java, because floating point causes rounding errors.
- JVM runs in UTC and all timestamps are stored as TIMESTAMPTZ. Local time is applied only at display.