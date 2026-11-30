# Simulador de Sistema Operativo — SW407 (UNI, 2026-2)

Simulador de gestión de **procesos, memoria y dispositivos de E/S** para el Trabajo Final de Sistemas Operativos (docente Carlos Nelson Ramos Montes). Motor en Java 17 puro, sin dependencias de la interfaz, e interfaz en JavaFX con CSS. Versión **1.0.0**.

| Seguimiento | Documentos |
| --- | --- |
| [Notion — requisitos, pruebas y decisiones](https://app.notion.com/p/4022a793ea1981769170d354d72d1722) | [Drive — proyecto final](https://drive.google.com/drive/folders/1Whkfyop0zoCWvsbbNxIhk6anHhCM3zdJ) |

## Ejecutable para Windows

Cada push a `main` genera el ejecutable en GitHub Actions: en la pestaña **Actions**, abrir la última ejecución de **CI** y descargar el artefacto **`SimuladorSO-windows`**. Al descomprimirlo, `SimuladorSO\SimuladorSO.exe` abre el simulador; no necesita Java instalado, porque `jpackage` incluye su propio entorno de ejecución.

## Requisitos para compilar

- JDK 17 o superior (recomendado: Temurin 21). Trae `jpackage`.
- Maven 3.9 o superior.

## Comandos

| Comando | Qué hace |
| --- | --- |
| `mvn verify` | Compila y corre todas las pruebas (JUnit 5) |
| `mvn javafx:run` | Abre la interfaz |
| `mvn package` | Genera `target/libs/simulador-so.jar` con sus dependencias |
| `jpackage --type app-image --name SimuladorSO --app-version 1.0.0 --input target/libs --main-jar simulador-so.jar --main-class pe.uni.so.Lanzador --dest dist` | Genera `dist/SimuladorSO/SimuladorSO.exe` |
| `python herramientas/trazabilidad.py target/surefire-reports` | Matriz requisito → pruebas → estado |

GitHub Actions corre `mvn verify` y la matriz de trazabilidad en cada push y PR, y genera el `.exe` en cada push a `main` (o a pedido, con *Run workflow*).

## Uso rápido

1. **Gestor de máquinas** (ventana inicial, al estilo de VirtualBox): elegir o crear una máquina (RAM, tamaño de página, velocidad de CPU, política, quantum, grado de multiprogramación, estrategia de asignación, carga total o bajo demanda, reemplazo FIFO/LRU, dispositivos y semilla) y pulsar **Iniciar**.
2. **Carga**: lote oficial de 20 procesos o N procesos aleatorios con semilla.
3. **Ventana de la máquina**: arena con el flujo del diagrama «Ingreso de un proceso», panel lateral (PCB y propiedades), panel inferior «Eventos y E/S» y línea de tiempo para volver a cualquier instante. Vistas: Procesos y Gantt, Memoria, Entrada/salida e Interrupciones.

| Tecla | Acción |
| --- | --- |
| Espacio | Reproducir o pausar |
| → / ← | Avanzar o retroceder un tick |
| Inicio / Fin | Reiniciar en t = 0 / correr hasta el final |
| P / G | Ingresar un proceso / generar N procesos en plena corrida |
| E | Provocar un error (E01–E03) en el proceso que tiene la CPU |
| C | Comparar configuraciones (políticas y estrategias, con exportación a CSV) |
| F | Ajustar la arena a la ventana |

## Estructura

```text
src/main/java/pe/uni/so/
  Lanzador         Punto de entrada del .exe (abre ui.App)
  procesos/        Estado (5 estados, 6 transiciones), Pcb, CampoPcb (22 campos), Colas, CreadorProcesos,
                   PedidoES, CodigoError (E01–E04), ModuloErrores (ecuación 7: 0,5 % del acumulado)
  planificacion/   PoliticaPlanificacion (Strategy): Fcfs, Sjf, Srtf, Prioridad, RoundRobin; Despachador,
                   SimuladorCpu, Metricas, PlanificadorLargoPlazo, PlanificadorMedianoPlazo
  motor/           Kernel (tick a tick, momentos a–e), Instantanea (foto inmutable por tick), ObservadorTick,
                   Momento, Modo, ColorEstado
  memoria/         EspacioProceso (4 segmentos), EstrategiaAsignacion (primer, mejor y peor ajuste), MapaBits,
                   Mmu, TablaPaginas, GestorMemoria (paginación bajo demanda, cuotas, reemplazo FIFO/LRU), PoliticaFisica
  interrupciones/  TipoInterrupcion (IVT: hardware, software y excepciones), ControladorInterrupciones (PIC 8259)
  es/              Dispositivo, SolicitudES (bloque de petición), GestorES, AccionTeclado, VelocidadDispositivo
  aleatorio/       Lcg (generador con semilla), Ecuaciones (1 a 8)
  configuracion/   Configuracion (máquina), Maquina, RepositorioMaquinas, GestorMaquinas, FormularioMaquina
  sesion/          SesionSimulacion (historial y línea de tiempo), PlanCarga, registros de procesos y de E/S,
                   TablaVectores, TraductorDirecciones, geometría y animación de la arena (sin JavaFX)
  comparador/      Comparador, Resultado, Columna, OpcionesComparacion, ExportadorCsv
  excepciones/     Errores propios del simulador
  ui/              App, gestor de máquinas, VentanaMaquina, vistas, diálogos y estilos (tema claro y oscuro)
src/test/java/     Pruebas: ejercicios del profesor, requisitos e invariantes
herramientas/      trazabilidad.py
```

La interfaz solo lee `Instantanea`; el motor no importa nada de `ui` ni de JavaFX.

## Reglas del equipo

1. Cada cambio sale de una tarjeta de Notion y usa su código (P5, M6…).
2. Rama `feat/<código>-<tema>` desde `develop`; PR hacia `develop` con la plantilla.
3. Cada prueba lleva `@DisplayName("[CÓDIGO] …")`; si reproduce un ejercicio del profesor, usa sus valores exactos.
4. El motor no importa nada de `ui` ni de JavaFX.
5. `main` solo recibe merges desde `develop` con todas las pruebas en verde.

## Estado al 30/11/2026 — versión 1.0.0

Funcionalidad completa en `develop` (PR #1 a #28) con **293 pruebas** automáticas en verde:

- **Procesos y planificación:** 5 estados, PCB de 22 campos, FCFS, SJF, SRTF, Prioridad y Round Robin, largo plazo con grado de multiprogramación, los 5 momentos del planificador, métricas y diagrama de Gantt.
- **Memoria:** paginación segmentada, primer, mejor y peor ajuste sobre un mapa de bits, MMU con protección, carga total o bajo demanda con cuotas proporcionales y reemplazo local FIFO/LRU, traductor de direcciones.
- **E/S e interrupciones:** cinco dispositivos con cola FIFO, PIC 8259 (IRR, IMR, ISR, EOI), llamada 0x80, señal de teclado (E04), transferencia DMA al búfer del proceso al cerrar cada E/S (bits R y M, fallos de página bajo demanda).
- **Errores:** módulo de errores con la ecuación 7 (un proceso errado por cada 200 del acumulado: 5 en una corrida de 1000) y excepciones 0x00, 0x06 y 0x0D; inyección manual para la demostración.
- **Interfaz:** gestor de máquinas, arena animada, línea de tiempo con re-simulación determinista, ingreso de procesos en plena corrida (hasta 1000), comparador de políticas y estrategias con exportación a CSV.

Limitaciones conocidas: el planificador de mediano plazo (suspensión y swap) tiene pruebas propias, pero el `Kernel` no lo invoca durante la simulación; con búferes de 512 B y páginas de 32 KiB o más, la DMA produce un único fallo de página por proceso, por lo que FIFO y LRU no se distinguen en la corrida automática.
