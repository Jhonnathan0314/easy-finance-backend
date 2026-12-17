#!/bin/sh
# Doble controlado de pg_dump para los tests: NO toca ninguna base de datos.
if [ "$1" = "--version" ]; then
  echo "pg_dump (PostgreSQL) 17.0 (fake de pruebas)"
  exit 0
fi
if [ -z "$PGPASSWORD" ]; then
  echo "falta PGPASSWORD en el entorno" >&2
  exit 3
fi
for a in "$@"; do
  case "$a" in
    *"$PGPASSWORD"*) echo "la contraseña apareció en los argumentos" >&2; exit 4 ;;
    -c|-e) echo "intento de ejecutar comandos" >&2; exit 5 ;;
  esac
done
# volcado falso pero determinista (cabecera de formato custom + relleno)
printf 'PGDMP-FAKE\n'
echo "args: $*"
head -c 300000 /dev/zero | tr '\0' 'x'
