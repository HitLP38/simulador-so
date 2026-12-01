package pe.uni.so.motor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pe.uni.so.es.Dispositivo;
import pe.uni.so.es.SolicitudES;
import pe.uni.so.es.VelocidadDispositivo;
import pe.uni.so.interrupciones.TipoInterrupcion;
import pe.uni.so.memoria.GestorMemoria;
import pe.uni.so.memoria.Reemplazo;
import pe.uni.so.procesos.CodigoError;
import pe.uni.so.procesos.Estado;

/**
 * Foto inmutable de la máquina al inicio del instante {@code t}, es decir, al cerrar el tick [t − 1, t). Es
 * la única fuente de datos de las vistas y no guarda referencias a objetos vivos del simulador, por lo que
 * puede entregarse a otro hilo sin copiarse. La foto inicial (t = 0) se toma al crear el Kernel.
 * Requisito: P16.
 * @param t instante de la foto
 * @param cpu estado del procesador
 * @param nuevos PID de los procesos que intentaron entrar y siguen en Nuevo, en orden
 * @param listos PID de la cola de listos, en orden
 * @param procesos una ficha por proceso, en orden de ingreso
 * @param dispositivos una ficha por dispositivo
 * @param pic registros del controlador de interrupciones
 * @param memoria resumen de la memoria, o null si no hay gestor de memoria
 * @param sucesos eventos de la bitácora ocurridos en el tick
 */
public record Instantanea(int t, Cpu cpu, List<Integer> nuevos, List<Integer> listos, List<Proceso> procesos,
                          List<FichaDispositivo> dispositivos, Pic pic, Memoria memoria, List<Suceso> sucesos) {

    /** PID que indica ausencia de proceso. */
    public static final int NINGUNO = -1;

    public Instantanea {
        nuevos = List.copyOf(nuevos);
        listos = List.copyOf(listos);
        procesos = List.copyOf(procesos);
        dispositivos = List.copyOf(dispositivos);
        sucesos = List.copyOf(sucesos);
    }

    /** Marcas que acompañan al color del estado; no son estados adicionales. */
    public enum Insignia {
        /** Vuelve a Listo en este tick porque otro proceso lo expropió. */
        EXPROPIADO,
        /** Vuelve a Listo en este tick porque agotó su quantum. */
        FIN_QUANTUM,
        /** Su memoria está en el área de intercambio. */
        SUSPENDIDO,
        /** Intentó entrar en el momento d y sigue en Nuevo por falta de memoria o por el grado. */
        ESPERA_MEMORIA,
        /** Tiene pendiente la señal CANCELAR del teclado. */
        CANCELACION_PENDIENTE,
        /** Terminó con un código de error. */
        ERROR
    }

    /**
     * Ficha de un proceso: campos de su PCB y causa de su estado.
     * @param anterior estado en la foto anterior
     * @param color color del estado en hexadecimal
     * @param momento momento a–e que causó el cambio en el tick, o null
     * @param motivo explicación del último cambio del tick, o cadena vacía
     * @param dispositivo dispositivo en cuya cola espera, o null
     * @param marcos marcos de RAM que ocupa (0 si no es residente)
     * @param cuota marcos reservados por la asignación proporcional
     * @param error código de error, o null
     */
    public record Proceso(int pid, int llegada, int burst, int restante, int prioridad, Estado estado, Estado anterior,
                          String color, Set<Insignia> insignias, Momento momento, String motivo, int pc,
                          int quantumRestante, Dispositivo dispositivo, int espera, int cpu, int bloqueado,
                          int pedidosES, int marcos, int cuota, CodigoError error, boolean usuario) {
        public Proceso { insignias = Set.copyOf(insignias); }

        /** Indica si el proceso cambió de estado en este tick. */
        public boolean cambio() { return estado != anterior; }

        public boolean tiene(Insignia i) { return insignias.contains(i); }

        /** PC en hexadecimal. */
        public String pcHex() { return "0x" + String.format("%08X", pc); }
    }

    /**
     * Estado del procesador.
     * @param enCpu PID que tiene la CPU, o {@link #NINGUNO}
     * @param ejecuto PID que usó la CPU durante el tick, o {@link #NINGUNO}
     * @param quantum quantum vigente (0: sin límite)
     * @param usado ticks en CPU desde el despacho
     * @param velocidad instrucciones por tick
     * @param llamadasSistema llamadas al sistema 0x80 acumuladas
     */
    public record Cpu(Modo modo, int enCpu, int ejecuto, String politica, int quantum, int usado, double velocidad,
                      int despachos, int desalojos, double tiempoDespacho, int llamadasSistema) {
        public boolean libre() { return enCpu == NINGUNO; }
    }

    /** Registros del PIC 8259: IRR (pendientes), IMR (enmascaradas) e ISR (en servicio). */
    public record Pic(List<TipoInterrupcion> pendientes, List<TipoInterrupcion> enmascaradas,
                      List<TipoInterrupcion> enServicio, Map<TipoInterrupcion, Integer> atendidas,
                      Map<TipoInterrupcion, Integer> levantadas) {
        public Pic {
            pendientes = List.copyOf(pendientes);
            enmascaradas = List.copyOf(enmascaradas);
            enServicio = List.copyOf(enServicio);
            atendidas = Map.copyOf(atendidas);
            levantadas = Map.copyOf(levantadas);
        }

        /** Constructor sin contador de levantamientos. */
        public Pic(List<TipoInterrupcion> pendientes, List<TipoInterrupcion> enmascaradas,
                   List<TipoInterrupcion> enServicio, Map<TipoInterrupcion, Integer> atendidas) {
            this(pendientes, enmascaradas, enServicio, atendidas, Map.of());
        }

        public int atendidas(TipoInterrupcion t) { return atendidas.getOrDefault(t, 0); }

        /** Levantamientos acumulados de la línea. */
        public int levantadas(TipoInterrupcion t) { return levantadas.getOrDefault(t, 0); }
    }

    /**
     * Dispositivo y su cola FIFO.
     * @param cola PID en espera; el primero es el atendido
     * @param atendiendo PID del pedido en servicio, o {@link #NINGUNO}
     * @param restante ticks restantes del pedido en servicio, o -1
     * @param operacion operación del pedido en servicio, o null
     * @param trabajados ticks trabajados en el pedido en servicio, o -1
     */
    public record FichaDispositivo(Dispositivo dispositivo, VelocidadDispositivo velocidad, List<Integer> cola,
                                   int atendiendo, int restante, SolicitudES.Operacion operacion, int trabajados) {
        public FichaDispositivo { cola = List.copyOf(cola); }

        public int irq() { return dispositivo.interrupcion.vector - 0x20; }
        public boolean libre() { return atendiendo == NINGUNO; }
    }

    /**
     * Resumen de la memoria física.
     * @param muestra marcos libres y ocupados, huecos y fragmentación del instante
     * @param reemplazo algoritmo de reemplazo, o null con carga total
     * @param bloque tamaño de página y de marco, en bytes
     * @param ocupacion marcos ocupados en bloques contiguos por proceso
     * @param procesos memoria de cada proceso residente, por PID
     */
    public record Memoria(int marcos, GestorMemoria.Muestra muestra, String estrategia, Reemplazo reemplazo, int fallosPagina,
                          long bloque, List<GestorMemoria.BloqueMarcos> ocupacion, Map<Integer, MemoriaProceso> procesos) {
        public Memoria {
            ocupacion = List.copyOf(ocupacion);
            procesos = Map.copyOf(procesos);
        }

        /** Indica si la memoria trabaja bajo demanda. */
        public boolean bajoDemanda() { return reemplazo != null; }

        /** Memoria del proceso, si es residente. */
        public Optional<MemoriaProceso> de(int pid) { return Optional.ofNullable(procesos.get(pid)); }
    }

    /**
     * Memoria de un proceso residente: tabla de páginas comprimida, límites de segmentos y, bajo demanda, su
     * cuota, el contenido de cada marco y la próxima víctima.
     */
    public record MemoriaProceso(int pid, List<GestorMemoria.TramoPaginas> tabla, List<GestorMemoria.LimitesSegmento> segmentos,
                                 int cuota, List<Long> marcosLocales, long proximaVictima) {
        public MemoriaProceso {
            tabla = List.copyOf(tabla);
            segmentos = List.copyOf(segmentos);
            marcosLocales = marcosLocales == null ? List.of() : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(marcosLocales));
        }

        /** Páginas cargadas en memoria (bit v). */
        public int paginasValidas() { return tabla.stream().filter(GestorMemoria.TramoPaginas::valida).mapToInt(GestorMemoria.TramoPaginas::paginas).sum(); }

        /** Páginas registradas en la tabla (v o i). */
        public int paginasRegistradas() { return tabla.stream().mapToInt(GestorMemoria.TramoPaginas::paginas).sum(); }
    }

    /** Evento de la bitácora, sin referencias a la PCB. */
    public record Suceso(int t, Momento momento, int pid, String detalle) {
        @Override public String toString() { return "t=" + t + " (" + momento + ") P" + pid + ": " + detalle; }
    }

    public Optional<Proceso> proceso(int pid) { return procesos.stream().filter(p -> p.pid() == pid).findFirst(); }

    public List<Proceso> en(Estado e) { return procesos.stream().filter(p -> p.estado() == e).toList(); }

    public FichaDispositivo dispositivo(Dispositivo d) {
        return dispositivos.stream().filter(f -> f.dispositivo() == d).findFirst().orElseThrow();
    }

    /** Procesos que cambiaron de estado en este tick. */
    public List<Proceso> cambios() { return procesos.stream().filter(Proceso::cambio).toList(); }

    /** Indica si todos los procesos terminaron. */
    public boolean terminada() { return procesos.stream().allMatch(p -> p.estado() == Estado.TERMINADO); }
}
