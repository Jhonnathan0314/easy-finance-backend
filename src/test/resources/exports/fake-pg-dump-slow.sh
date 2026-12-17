#!/bin/sh
if [ "$1" = "--version" ]; then echo "pg_dump (PostgreSQL) 17.0 (fake de pruebas)"; exit 0; fi
printf 'PGDMP-LENTO'
sleep 60
