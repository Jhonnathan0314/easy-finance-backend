#!/bin/sh
if [ "$1" = "--version" ]; then echo "pg_dump (PostgreSQL) 17.0 (fake de pruebas)"; exit 0; fi
echo "pg_dump: error: simulacro de fallo de conexión" >&2
printf 'PGDMP-PARCIAL'
exit 1
