# CICLOS-01 — Pendientes independientes (no forman parte de F2)

## EF-18: el refresco de recurrencias no lee `day_spec` en las reglas `CYCLE`
- **Defecto preexistente** (anterior a F2, no introducido por F2). `AlertUseCase.refreshInternal` genera las fechas de las ocurrencias de las reglas `frequency = 'CYCLE'` a partir del inicio de cada ventana operativa sin leer `recurrence_rules.day_spec`; por eso `CYCLE_START`, `CYCLE_END` y `DAY_n` producen la misma fecha (inicio de ventana).
- **Impacto en F2:** ninguno funcional: `applyUniform` regenera las ocurrencias con la lógica vigente del refresco, sea cual sea. Cuando se corrija, bastará con que el refresco use `day_spec`; no cambia el contrato de F2.
- **Estado:** pendiente, a tratar como tarea independiente (corrección + pruebas de EF-18). No se corrige en el PR de F2.
