-- Local cluster setup only. Flyway owns the application schema in each database.
\getenv app_password RESERVEX_APP_PASSWORD
\getenv migration_password RESERVEX_MIGRATION_PASSWORD

SELECT format('CREATE ROLE reservex_app LOGIN PASSWORD %L', :'app_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'reservex_app') \gexec

SELECT format('CREATE ROLE reservex_migrator LOGIN PASSWORD %L', :'migration_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'reservex_migrator') \gexec

SELECT 'CREATE DATABASE reservex_test'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'reservex_test') \gexec

GRANT CREATE ON DATABASE reservex, reservex_test TO reservex_migrator;
