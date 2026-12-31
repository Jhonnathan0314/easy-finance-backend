# Instrucciones de trabajo

Reglas permanentes de Easy Finance para asistentes de código (Claude Code y Codex).

- Resolver exclusivamente el requerimiento solicitado, sin ampliar su alcance.
- Priorizar simplicidad, buenas prácticas, seguridad, mantenibilidad y reutilización; evitar sobreingeniería, abstracciones prematuras, refactorizaciones injustificadas y funcionalidades no solicitadas.
- Respetar la arquitectura, estructura, convenciones, componentes y estilos existentes de este repositorio.
- Mantener la documentación actualizada en su estructura definitiva (índice único: `docs/README.md`): modificar los documentos existentes y evitar duplicidades.
- Defectos o mejoras ajenos a la petición: documentarlos en la lista única de pendientes (`docs/PENDIENTES.md`) y no implementarlos sin autorización.
- No acumular archivos temporales, informes de implementación, capturas, evidencias históricas, laboratorios ni worktrees innecesarios; limpiar los recursos temporales propios al terminar. Conservar respaldos, auditoría, configuraciones necesarias y pruebas reutilizables.
- Pruebas proporcionales al cambio, sin debilitar aserciones ni repetir validaciones ajenas al alcance.
- El Docker Compose operativo único está en este repositorio (`docker-compose.yml`; guía en `docs/DESPLIEGUE.md`); no recrear servicios que no requieren cambios.
- No exponer secretos, credenciales ni datos financieros privados.
