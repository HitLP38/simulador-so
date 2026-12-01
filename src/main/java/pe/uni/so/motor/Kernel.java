package pe.uni.so.motor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pe.uni.so.es.AccionTeclado;
import pe.uni.so.es.Dispositivo;
import pe.uni.so.es.GestorES;
import pe.uni.so.es.SolicitudES;
import pe.uni.so.es.VelocidadDispositivo;
import pe.uni.so.excepciones.EventoInvalidoException;
import pe.uni.so.excepciones.ParametroInvalidoException;
import pe.uni.so.excepciones.SimuladorException;
import pe.uni.so.interrupciones.ControladorInterrupciones;
import pe.uni.so.interrupciones.TipoInterrupcion;
import pe.uni.so.memoria.EspacioProceso;
import pe.uni.so.memoria.GestorMemoria;
import pe.uni.so.memoria.Mmu;
import pe.uni.so.planificacion.Despachador;
import pe.uni.so.planificacion.PlanificadorLargoPlazo;
import pe.uni.so.planificacion.PoliticaPlanificacion;
import pe.uni.so.procesos.CodigoError;
import pe.uni.so.procesos.Colas;
import pe.uni.so.procesos.Estado;
import pe.uni.so.procesos.ModuloErrores;
import pe.uni.so.procesos.Pcb;
import pe.uni.so.procesos.PedidoES;

/**
 * Núcleo del simulador: avanza un tick a la vez y decide cuándo se invoca al planificador de corto plazo.
 * Cada momento (a–e) tiene su método y registra un evento en la bitácora.
 * Orden del tick: llegadas (d), interrupciones de fin de E/S (c), una única decisión de planificación (b o
 * despacho), una instrucción, un tick de trabajo de cada dispositivo, avance del reloj y llamada al sistema
 * pendiente (a). Un proceso que llega en t compite por la CPU en t; un dispositivo que termina en t devuelve
 * el proceso a Listo en t + 1.
 * El quantum se fija al despachar. La CPU pasa a modo KERNEL en cada tick, llamada al sistema o IRQ, y vuelve
 * a USUARIO al despachar. Al cerrar cada tick se toma una {@link Instantanea} y se notifica a los
 * {@link ObservadorTick} (patrón Observer).
 * Requisito: P6, P7, P8, P16, E5, E6.
 */
public class Kernel {

    /** Fallo de una vista al recibir la foto del instante t; la simulación continúa. */
    public record FalloObservador(int t, ObservadorTick observador, RuntimeException error) {}

    /** Evento de la bitácora: instante, momento y proceso afectado. */
    public record Evento(int t, Momento momento, Pcb proceso, String detalle) {
        @Override public String toString() { return "t=" + t + " (" + momento + ") " + proceso + ": " + detalle; }
    }

    private final PoliticaPlanificacion politica;
    private final PlanificadorLargoPlazo largoPlazo;       // null: memoria sin límite
    private final Map<Integer, Integer> ticksPorMemoria = new HashMap<>();   // pid → ticks sin entrar por falta de memoria
    private int ultimoRechazoPid = -1, ultimoRechazoT = -1;                  // último rechazo contado (pid, t)
    private final Colas colas = new Colas();
    private final Despachador despachador;
    private final double instruccionesPorTick;             // velocidad de la CPU
    private final List<Pcb> procesos;
    private final List<Pcb> porLlegar;
    private final List<Evento> bitacora = new ArrayList<>();
    private final List<GestorMemoria.Muestra> historialMemoria = new ArrayList<>();
    private final ControladorInterrupciones pic = new ControladorInterrupciones();
    private final GestorES gestorES = new GestorES(colas, pic);
    private final StringBuilder gantt = new StringBuilder();
    private int t, usado, desalojos;
    private int quantumDespacho;                           // quantum vigente, fijado al despachar
    private Modo modo = Modo.KERNEL;                        // bit de modo de la CPU
    private boolean revisarExpropiacion;                   // hubo un momento c o d en este instante
    private Pcb pedidoAlTerminarTick;                      // proceso que llegó a su pedido de E/S en este tick
    private static final int BYTES_POR_PEDIDO = 512;       // un sector por pedido

    /** Fotos conservadas para la línea de tiempo; las más antiguas se descartan. */
    public static final int CAPACIDAD_HISTORIAL = 2_000;
    private final List<Instantanea> historial = new ArrayList<>();
    private final List<ObservadorTick> observadores = new ArrayList<>();
    private int capacidadHistorial = CAPACIDAD_HISTORIAL;
    private Instantanea ultima;
    private boolean conFotos = true;                       // desactivado por el comparador para mayor velocidad
    private int llamadasSistema;                           // llamadas 0x80 acumuladas
    private int finesQuantum;                              // fines de quantum acumulados
    private int dmaLecturas, dmaEscrituras;                // transferencias por DMA al cerrar la E/S
    private ModuloErrores moduloErrores;                   // null: ningún proceso falla por sí solo
    private final Map<TipoInterrupcion, Integer> excepciones = new EnumMap<>(TipoInterrupcion.class);   // excepciones atendidas por vector
    private int inicioTick;                                // primer evento de la bitácora aún no incluido en una foto
    private Pcb ejecuto;                                   // proceso que usó la CPU en el tick
    private final Set<Integer> expropiadosTick = new HashSet<>(), finQuantumTick = new HashSet<>();
    private GestorMemoria.Muestra ultimaMuestra;
    private List<Integer> esperanAdmision = List.of();     // procesos que intentaron entrar y siguen en Nuevo
    /** Fallos de vistas conservados; los más antiguos se descartan. */
    public static final int MAX_FALLOS_OBSERVADORES = 100;
    private final ArrayDeque<FalloObservador> fallosObservadores = new ArrayDeque<>();
    private long totalFallosObservadores;

    public Kernel(PoliticaPlanificacion politica, List<Pcb> procesos, PlanificadorLargoPlazo largoPlazo) {
        this(politica, procesos, largoPlazo, 0, 1);
    }

    /**
     * Kernel de una máquina configurada, con el costo del cambio de contexto (ms) y la velocidad de la CPU en
     * instrucciones por tick. Requisito: G5.
     */
    public Kernel(PoliticaPlanificacion politica, List<Pcb> procesos, PlanificadorLargoPlazo largoPlazo,
                  double costoDespacho, double instruccionesPorTick) {
        this(politica, procesos, largoPlazo, costoDespacho, instruccionesPorTick, Map.of());
    }

    /**
     * Igual que el anterior, con la velocidad de cada dispositivo, aplicada antes de la foto inicial.
     * Requisito: G5.
     */
    public Kernel(PoliticaPlanificacion politica, List<Pcb> procesos, PlanificadorLargoPlazo largoPlazo,
                  double costoDespacho, double instruccionesPorTick, Map<Dispositivo, VelocidadDispositivo> velocidades) {
        if (velocidades == null) throw new ParametroInvalidoException("Faltan las velocidades de los dispositivos");
        if (!(instruccionesPorTick > 0) || Double.isInfinite(instruccionesPorTick))
            throw new ParametroInvalidoException("La velocidad de la CPU debe ser > 0 instrucciones por tick");
        this.despachador = new Despachador(costoDespacho);
        this.instruccionesPorTick = instruccionesPorTick;
        this.politica = politica;
        this.largoPlazo = largoPlazo;
        this.procesos = new ArrayList<>(List.copyOf(procesos));   // crece con los procesos ingresados durante la simulación
        this.porLlegar = new ArrayList<>(procesos);
        porLlegar.sort(Comparator.comparingInt(p -> p.llegada));   // ordenamiento estable: respeta el orden de ingreso
        if (largoPlazo != null && largoPlazo.gestor() != null && largoPlazo.gestor().bajoDemanda()) {
            Map<Integer, EspacioProceso> espacios = new LinkedHashMap<>();   // cuotas proporcionales iniciales
            for (Pcb p : procesos) if (p.espacio() != null) espacios.put(p.pid, p.espacio());
            if (!espacios.isEmpty()) largoPlazo.gestor().repartirCuotas(espacios);
        }
        velocidades.forEach(gestorES::fijarVelocidad);
        if (gestorMemoriaOpcional() != null) ultimaMuestra = gestorMemoriaOpcional().muestra(0);
        guardar(capturar());                               // foto inicial: t = 0, todos en Nuevo
    }

    public Kernel(PoliticaPlanificacion politica, List<Pcb> procesos) { this(politica, procesos, null); }

    /**
     * Activa el módulo de errores: cada proceso elegido por la ecuación 7 falla en la instrucción sorteada.
     * Se aplica a los procesos que aún no ejecutaron y a los que ingresen después. Requisito: P9, P10.
     */
    public void activarErrores(ModuloErrores modulo) {
        if (modulo == null) throw new ParametroInvalidoException("Falta el módulo de errores");
        if (moduloErrores != null) throw new EventoInvalidoException("El módulo de errores ya está activo");
        moduloErrores = modulo;
        for (Pcb p : procesos) planificarFallo(p);
    }

    private void planificarFallo(Pcb p) {
        if (moduloErrores == null || p.estado() == Estado.TERMINADO || p.falloEn() > 0) return;
        moduloErrores.fallo(p).ifPresent(f -> {
            if (f.instruccion() > p.ejecutadas()) p.planificarFallo(f.instruccion(), f.codigo());
        });
    }

    /**
     * Hace fallar al proceso en ejecución en su próxima instrucción con el código dado (E01–E03). No depende
     * de la semilla.
     * Requisito: P9.
     * @return el proceso que fallará
     */
    public Pcb provocarError(CodigoError codigo) {
        Pcb p = exigirEnCpu("provocar un error");
        p.planificarFallo(p.ejecutadas() + 1, codigo);     // valida el código y que queden instrucciones
        return p;
    }

    /** Excepciones de la CPU atendidas, por vector. Requisito: P9. */
    public Map<TipoInterrupcion, Integer> excepciones() { return Collections.unmodifiableMap(excepciones); }

    /** Cantidad de procesos terminados por una excepción. Requisito: P9, P10. */
    public int abortados() { return excepciones.values().stream().mapToInt(Integer::intValue).sum(); }

    /**
     * Ingresa procesos con la simulación en curso. Se insertan en la cola de llegadas detrás de los de su
     * mismo instante y se admiten en el momento d; bajo demanda reciben su cuota. La foto actual se actualiza
     * para mostrarlos en Nuevo. No depende de la semilla.
     * Requisito: P14, P18.
     */
    public void ingresar(List<Pcb> nuevos) {
        if (nuevos == null || nuevos.isEmpty()) throw new ParametroInvalidoException("No hay procesos para ingresar");
        GestorMemoria gm = gestorMemoriaOpcional();
        boolean conCuotas = gm != null && gm.bajoDemanda();
        Set<Integer> pids = new HashSet<>();
        for (Pcb p : procesos) pids.add(p.pid);
        for (Pcb p : nuevos) {                                   // se valida todo el lote antes de modificar el estado
            if (p == null) throw new ParametroInvalidoException("Falta un proceso para ingresar");
            if (!pids.add(p.pid)) throw new ParametroInvalidoException("Ya existe un proceso con PID " + p.pid);
            if (p.estado() != Estado.NUEVO) throw new ParametroInvalidoException(p + " ya fue admitido (" + p.estado() + ")");
            if (p.llegada < t) throw new ParametroInvalidoException(p + " llegaría en t = " + p.llegada + ", antes del instante actual (" + t + ")");
            if (conCuotas && p.espacio() == null) throw new ParametroInvalidoException(p + " no tiene espacio de proceso para su cuota de marcos");
        }
        for (Pcb p : nuevos) {
            if (conCuotas) gm.agregarCuota(p.pid, p.espacio());
            planificarFallo(p);                                  // el módulo de errores también aplica a los ingresados
            procesos.add(p);
            int i = porLlegar.size();
            while (i > 0 && porLlegar.get(i - 1).llegada > p.llegada) i--;
            porLlegar.add(i, p);
        }
        Instantanea f = ultima;
        List<Instantanea.Proceso> fichas = new ArrayList<>(f.procesos());
        for (Pcb p : nuevos) {
            int cuota = gm != null && gm.tieneCuota(p.pid) ? gm.cuota(p.pid) : 0;
            fichas.add(new Instantanea.Proceso(p.pid, p.llegada, p.burst, p.restante(), p.prioridad, p.estado(), p.estado(),
                    ColorEstado.de(p.estado()), Set.of(), null, "", p.pc(), p.quantumRestante(), p.dispositivo(),
                    p.espera(), p.cpu(), p.bloqueado(), p.pedidosES(), 0, cuota, p.error(), p.ingresadoPorUsuario()));
        }
        Instantanea actualizada = new Instantanea(f.t(), f.cpu(), f.nuevos(), f.listos(), fichas, f.dispositivos(), f.pic(),
                f.memoria(), f.sucesos());
        historial.set(historial.size() - 1, actualizada);
        ultima = actualizada;
    }

    /** Ejecuta un tick: eventos del instante t, una decisión de planificación y una instrucción. */
    public void paso() {
        ejecuto = null;
        expropiadosTick.clear();
        finQuantumTick.clear();
        modo = Modo.KERNEL;                                // la interrupción del reloj entra al kernel
        momentoD();
        atenderInterrupciones();                           // momento c: fin de E/S por IRQ
        planificar();
        if (colas.enCpu() != null) modo = Modo.USUARIO;    // paso 4 del despachador: vuelve a modo usuario
        ejecutar();
        gestorES.avanzar();                                // cada dispositivo trabaja un tick
        if (gestorMemoriaOpcional() != null) {
            ultimaMuestra = gestorMemoriaOpcional().muestra(t);
            historialMemoria.add(ultimaMuestra);           // registro de memoria por tick
        }
        t++;
        emitirPedidoDebido();
        if (!conFotos) {                                   // modo rápido: sin foto ni avisos
            inicioTick = bitacora.size();
            return;
        }
        Instantanea foto = capturar();                     // foto al cerrar el tick
        guardar(foto);
        avisar(foto);
    }

    /**
     * Entrega la foto a cada observador. El fallo de una vista no deshace el tick ni afecta a las demás; se
     * registra en {@link #fallosObservadores()}.
     */
    private void avisar(Instantanea foto) {
        for (ObservadorTick o : List.copyOf(observadores)) {
            try {
                o.alCerrarTick(foto);
            } catch (RuntimeException e) {
                fallosObservadores.addLast(new FalloObservador(foto.t(), o, e));
                if (fallosObservadores.size() > MAX_FALLOS_OBSERVADORES) fallosObservadores.removeFirst();
                totalFallosObservadores++;
            }
        }
    }

    /**
     * El PIC entrega las IRQ pendientes por prioridad; para cada una se ejecuta su rutina y se envía el EOI.
     * Una IRQ cuyo servicio no terminó se descarta y una enmascarada queda pendiente.
     */
    private void atenderInterrupciones() {
        Optional<TipoInterrupcion> irq;
        while ((irq = pic.reconocer()).isPresent()) {
            Dispositivo d = Dispositivo.de(irq.get());
            if (d != null && gestorES.servicioTerminado(d)) finES(d);
            pic.finDeInterrupcion();
        }
    }

    /**
     * Corre hasta que todos los procesos terminen. Falla si la CPU queda ociosa sin listos ni llegadas
     * futuras.
     */
    public void ejecutarTodo() { ejecutarHasta(Integer.MAX_VALUE); }

    /** Como {@link #ejecutarTodo()}, con un tope de ticks. Devuelve true si terminaron todos los procesos. */
    public boolean ejecutarHasta(int limite) {
        while (!terminado() && t < limite) {
            momentoD();                                    // admite antes de evaluar si la CPU está ociosa
            boolean ociosa = colas.enCpu() == null && listosResidentes().isEmpty();
            boolean llegadaFutura = !porLlegar.isEmpty() && porLlegar.get(0).llegada > t;
            if (ociosa && !llegadaFutura && !gestorES.ocupado())
                throw new EventoInvalidoException("t=" + t + ": nadie puede ejecutar; quedan procesos bloqueados, suspendidos o sin memoria");
            paso();
        }
        return terminado();
    }

    // Los 5 momentos

    /**
     * Momento a: llamada al sistema 0x80 (software, síncrona). El proceso en ejecución entrega el bloque de
     * petición, pasa a Bloqueado al final de la cola del dispositivo y la CPU queda libre. Requisito: E2, E3.
     */
    public void llamadaSistema(SolicitudES s) {
        if (s == null) throw new ParametroInvalidoException("La llamada al sistema 0x80 necesita un bloque de petición");
        Pcb p = colas.enCpu();
        if (p == null) throw new EventoInvalidoException("t=" + t + ": llamada al sistema con la CPU libre");
        if (s.pid() != p.pid) throw new EventoInvalidoException("La solicitud es de P" + s.pid() + ", pero ejecuta " + p);
        colas.bloquearEnCpu(s.dispositivo());
        modo = Modo.KERNEL;                                // trap: vector 0x80
        llamadasSistema++;
        p.registrarPedidoES();
        gestorES.registrar(p, s);
        registrar(t, Momento.A, p, "llamada al sistema 0x80: " + s + "; espera en su cola");
    }

    /**
     * Momento a sin bloque de petición: el gestor no atiende el pedido y lo cierra quien lo creó con
     * {@link #finES}.
     */
    public void pedirES(Dispositivo d) {
        Pcb p = colas.enCpu();
        if (p == null) throw new EventoInvalidoException("t=" + t + ": pedido de E/S con la CPU libre");
        colas.bloquearEnCpu(d);
        modo = Modo.KERNEL;
        p.registrarPedidoES();
        registrar(t, Momento.A, p, "pide E/S a " + d + " (manual) y espera en su cola");
    }

    /**
     * Pulsación de tecla para el proceso que espera el teclado: completa la lectura y el proceso vuelve a
     * Listo en el siguiente tick. Con C queda además la señal CANCELAR, que termina el proceso con E04 cuando
     * vuelve a la CPU. Devuelve false si nadie lee del teclado o si el plazo ya venció.
     * Requisito: E9.
     */
    public boolean teclado(char tecla) {
        AccionTeclado accion = AccionTeclado.de(tecla);
        List<Pcb> cola = colas.cola(Dispositivo.TECLADO);
        if (cola.isEmpty()) return false;
        SolicitudES lectura = gestorES.solicitud(cola.get(0));
        if (lectura == null || lectura.operacion() != SolicitudES.Operacion.LEER) return false;   // no hay una lectura activa
        if (gestorES.servicioTerminado(Dispositivo.TECLADO)) return false;                        // tecla tardía: la lectura ya terminó
        if (accion == AccionTeclado.CANCELAR) cola.get(0).cancelar();
        gestorES.forzarFin(Dispositivo.TECLADO);
        return true;
    }

    /** El proceso en ejecución pide memoria dinámica; devuelve false si malloc falla. Requisito: M2. */
    public boolean malloc(long bytes) { return gestorMemoria().crecerHeap(exigirEnCpu("malloc").pid, bytes); }

    /** El proceso en ejecución apila {@code bytes}; la pila crece hacia abajo. Requisito: M2. */
    public void apilar(long bytes) { gestorMemoria().crecerPila(exigirEnCpu("apilar").pid, bytes); }

    /**
     * Acceso a memoria del proceso en ejecución; bajo demanda se atienden los fallos de página. Requisito:
     * M1, M4.
     */
    public Mmu.Traduccion acceder(long direccion, int bytes, boolean escritura) {
        return gestorMemoria().acceder(exigirEnCpu("acceder a memoria").pid, direccion, bytes, escritura);
    }

    private GestorMemoria gestorMemoria() {
        if (largoPlazo == null || largoPlazo.gestor() == null)
            throw new EventoInvalidoException("La simulación no tiene gestor de memoria");
        return largoPlazo.gestor();
    }

    private Pcb exigirEnCpu(String accion) {
        Pcb p = colas.enCpu();
        if (p == null) throw new EventoInvalidoException("t=" + t + ": " + accion + " con la CPU libre");
        return p;
    }

    /** Momento b: Ejecutando → Listo por fin de quantum o expropiación. */
    private void momentoB(Pcb saliente, String motivo) {
        registrar(t, Momento.B, saliente, motivo + "; vuelve al final de listos");
    }

    /**
     * Momento c: fin de E/S; el primero de la cola del dispositivo pasa a Listo, nunca directamente a la CPU.
     */
    public void finES(Dispositivo d) {
        Pcb p = colas.terminarES(d);
        modo = Modo.KERNEL;                                // IRQ del dispositivo
        p.completarPedidoES();
        String dma = transferir(p, gestorES.solicitud(p));      // la transferencia se hace antes de cerrar el pedido
        gestorES.completar(p);
        registrar(t, Momento.C, p, "IRQ " + ControladorInterrupciones.irq(d.interrupcion) + ": terminó su E/S en " + d + dma + " y pasa a Listo"
                + (p.cancelacionPendiente() ? " con la señal CANCELAR pendiente" : ""));
        revisarExpropiacion = true;
    }

    /**
     * Transferencia por DMA al cerrar la E/S: una lectura escribe en el búfer del proceso (bits R y M) y una
     * escritura lo lee (bit R). El acceso pasa por la MMU, por lo que bajo demanda puede producir fallos de
     * página.
     * Se transfiere la intersección de la solicitud con el segmento de datos, página por página. Si la
     * transferencia falla, el pedido se cierra igual y el motivo se registra en la bitácora.
     * Requisito: E7.
     * @return detalle para la bitácora, vacío si no hubo transferencia
     */
    private String transferir(Pcb p, SolicitudES s) {
        GestorMemoria gm = gestorMemoriaOpcional();
        if (gm == null || s == null || p.espacio() == null || !largoPlazo.residente(p)) return "";
        EspacioProceso e = p.espacio();
        long base = e.base(EspacioProceso.Segmento.DATOS), tam = e.tamano(EspacioProceso.Segmento.DATOS);
        long desde = Math.max(s.bufer(), base);                                  // intersección inclusiva
        long hasta = Math.min(s.bufer() + (long) s.bytes() - 1, base + tam - 1);   // de la solicitud y el segmento
        if (tam <= 0 || hasta < desde) return "";
        boolean lectura = s.operacion() == SolicitudES.Operacion.LEER;
        int fallos = gm.fallosPagina();
        long bloque = gm.mmu().bloque();
        try {
            for (long d = desde; d <= hasta; ) {
                long finPagina = (d / bloque + 1) * bloque - 1;                  // un tramo por página
                long f = Math.min(hasta, finPagina);
                gm.acceder(p.pid, d, (int) (f - d + 1), lectura);              // lectura: escribe en memoria (M); escritura: solo lee (R)
                d = f + 1;
            }
        } catch (SimuladorException ex) {
            return " (DMA no realizada: " + ex.getMessage() + ")";
        }
        fallos = gm.fallosPagina() - fallos;
        if (lectura) dmaLecturas++; else dmaEscrituras++;
        long bytes = hasta - desde + 1;
        String bufer = String.format("búfer 0x%X", desde);
        String fallo = fallos == 0 ? "" : "; " + fallos + (fallos == 1 ? " fallo de página" : " fallos de página");
        return " (DMA: " + bytes + " B " + (lectura ? "del dispositivo al " + bufer : "del " + bufer + " al dispositivo") + fallo + ")";
    }

    /** Transferencias DMA de lectura realizadas. Requisito: E7. */
    public int dmaLecturas() { return dmaLecturas; }
    public int dmaEscrituras() { return dmaEscrituras; }

    /**
     * Momento d: admite las llegadas del instante t. Si un proceso no cabe, espera en Nuevo y los siguientes
     * no se adelantan.
     */
    private void momentoD() {
        while (!porLlegar.isEmpty() && porLlegar.get(0).llegada <= t) {
            Pcb p = porLlegar.get(0);
            if (largoPlazo == null) colas.admitir(p);
            else if (!largoPlazo.admitir(p, colas)) {
                contarEsperaPorMemoria(p);                 // no entró por falta de memoria
                break;                                     // orden de llegada: evita la inanición
            }
            porLlegar.remove(0);
            registrar(t, Momento.D, p, "admitido, pasa a Listo");
            revisarExpropiacion = true;
        }
        esperanAdmision = porLlegar.stream().filter(p -> p.llegada <= t).map(p -> p.pid).toList();   // procesos que intentaron entrar y no lo lograron
    }

    /**
     * Suma como máximo un tick de espera por memoria por proceso e instante, porque {@link #ejecutarHasta}
     * invoca el momento d antes de {@link #paso()}. Requisito: M8.
     */
    private void contarEsperaPorMemoria(Pcb p) {
        if (p.pid == ultimoRechazoPid && t == ultimoRechazoT) return;
        if (largoPlazo.cabeEnMemoria(p)) return;               // no entró por el grado, no por memoria
        ultimoRechazoPid = p.pid;
        ultimoRechazoT = t;
        ticksPorMemoria.merge(p.pid, 1, Integer::sum);
    }

    /** Momento e: el proceso terminó al final del tick; libera la CPU y su memoria. */
    private void momentoE(Pcb p) {
        p.marcarFin(t + 1);
        colas.terminarEnCpu();
        modo = Modo.KERNEL;                                // la terminación entra al kernel
        if (largoPlazo != null && largoPlazo.residente(p)) largoPlazo.liberar(p);
        registrar(t + 1, Momento.E, p, "terminó y libera la CPU");
    }

    /**
     * Momento e por excepción: la instrucción provocó una excepción síncrona; el proceso termina con su
     * código de error y libera la CPU y la memoria. Requisito: P9.
     */
    private void abortar(Pcb p) {
        CodigoError c = p.codigoFallo();
        p.marcarFin(t + 1);
        p.registrarError(c);
        colas.terminarEnCpu();
        modo = Modo.KERNEL;                                // la excepción entra al kernel por su vector
        if (largoPlazo != null && largoPlazo.residente(p)) largoPlazo.liberar(p);
        excepciones.merge(c.excepcion, 1, Integer::sum);
        registrar(t + 1, Momento.E, p, String.format("excepción 0x%02X en su instrucción %d: el módulo de errores lo aborta con %s (%s)",
                c.excepcion.vector, p.falloEn(), c.name(), c.descripcion.toLowerCase()));
    }

    /**
     * Momento e por señal: al volver a la CPU con CANCELAR pendiente, el proceso termina con E04. Requisito:
     * E9.
     */
    private void terminarCancelado(Pcb p) {
        p.marcarInicio(t);
        p.marcarFin(t);
        p.registrarError(CodigoError.E04);
        colas.terminarEnCpu();
        modo = Modo.KERNEL;
        if (largoPlazo != null && largoPlazo.residente(p)) largoPlazo.liberar(p);
        registrar(t, Momento.E, p, "recibe la señal del teclado: cancelado por el usuario (E04)");
    }

    // Planificación

    /** Decide si hay cambio de contexto en este instante y, de haberlo, invoca al despachador. */
    private void planificar() {
        Pcb actual = colas.enCpu();
        List<Pcb> candidatos = listosResidentes();
        boolean cambiar = actual == null;                  // momentos a y e: CPU libre

        if (actual != null && usado >= quantumDespacho) {              // momento b: fin de quantum
            if (candidatos.isEmpty()) usado = 0;                        // único proceso: continúa con un quantum nuevo
            else { cambiar = true; finQuantumTick.add(actual.pid); finesQuantum++; momentoB(actual, "agotó su quantum de " + quantumDespacho); }
        } else if (actual != null && revisarExpropiacion && !candidatos.isEmpty()) {   // momentos c y d: evaluación de expropiación
            Pcb candidato = politica.elegir(candidatos);
            if (politica.expropia(candidato, actual)) {
                cambiar = true;
                desalojos++;
                expropiadosTick.add(actual.pid);
                momentoB(actual, "expropiado por " + candidato + " (" + politica.nombre() + ")");
            }
        }
        revisarExpropiacion = false;

        if (!cambiar) return;
        despachador.despachar(colas, politica, t);         // guarda el saliente y carga el entrante
        Pcb entrante = colas.enCpu();
        while (entrante != null && entrante.cancelacionPendiente()) {   // entrega de la señal CANCELAR
            terminarCancelado(entrante);
            despachador.despachar(colas, politica, t);
            entrante = colas.enCpu();
        }
        if (entrante != null) { entrante.marcarInicio(t); usado = 0; quantumDespacho = politica.quantum(); }
    }

    private void ejecutar() {
        colas.listos().forEach(Pcb::sumarEspera);
        procesos.stream().filter(p -> p.estado() == Estado.BLOQUEADO).forEach(Pcb::sumarBloqueado);
        Pcb actual = colas.enCpu();
        gantt.append(actual == null ? "-" : actual.pid).append(' ');
        ejecuto = actual;
        if (actual == null) return;
        actual.ejecutarTick(instruccionesPorTick);         // instrucciones que alcanza a ejecutar la CPU en el tick
        usado++;
        actual.fijarQuantumRestante(quantumDespacho == Integer.MAX_VALUE ? 0 : quantumDespacho - usado);
        if (actual.excepcion()) abortar(actual);           // la instrucción provocó una excepción
        else if (actual.restante() == 0) momentoE(actual);
        else if (actual.pedidoDebido().isPresent()) pedidoAlTerminarTick = actual;   // el pedido de E/S se emite al cerrar el tick
    }

    /**
     * Emite la llamada al sistema 0x80 del proceso que llegó a su pedido de E/S planificado (momento a).
     * Requisito: E2.
     */
    private void emitirPedidoDebido() {
        Pcb p = pedidoAlTerminarTick;
        pedidoAlTerminarTick = null;
        if (p == null || colas.enCpu() != p) return;
        PedidoES pedido = p.pedidoDebido().orElseThrow();
        p.marcarPedidoEmitido();
        long datos = p.espacio() == null ? 0 : p.espacio().base(EspacioProceso.Segmento.DATOS);   // búfer en el segmento de datos
        int bufer = (int) Math.min(datos, Integer.MAX_VALUE - BYTES_POR_PEDIDO);
        llamadaSistema(new SolicitudES(p.pid, pedido.dispositivo(), pedido.operacion(), bufer, BYTES_POR_PEDIDO, pedido.duracion()));
    }

    // Instantánea

    /** Arma la foto del instante t con los eventos registrados desde la foto anterior. */
    private Instantanea capturar() {
        List<Instantanea.Suceso> sucesos = new ArrayList<>();
        Map<Integer, Evento> ultimoEvento = new HashMap<>();
        for (Evento e : bitacora.subList(inicioTick, bitacora.size())) {
            sucesos.add(new Instantanea.Suceso(e.t(), e.momento(), e.proceso().pid, e.detalle()));
            ultimoEvento.put(e.proceso().pid, e);
        }
        inicioTick = bitacora.size();

        GestorMemoria gm = gestorMemoriaOpcional();
        List<Integer> nuevos = esperanAdmision;
        Set<Integer> esperan = new HashSet<>(nuevos);
        List<Instantanea.Proceso> fichas = new ArrayList<>();
        for (int i = 0; i < procesos.size(); i++) {
            Pcb p = procesos.get(i);
            Estado anterior = ultima == null || i >= ultima.procesos().size() ? p.estado() : ultima.procesos().get(i).estado();
            Evento e = ultimoEvento.get(p.pid);
            Momento momento = e == null ? null : e.momento();
            String motivo = e == null ? "" : e.detalle();
            if (p.estado() == Estado.EJECUTANDO && anterior != Estado.EJECUTANDO)
                motivo = (motivo.isEmpty() ? "" : motivo + "; ") + "el despachador le entrega la CPU (" + politica.nombre() + ")";
            Set<Instantanea.Insignia> insignias = EnumSet.noneOf(Instantanea.Insignia.class);
            if (expropiadosTick.contains(p.pid)) insignias.add(Instantanea.Insignia.EXPROPIADO);
            if (finQuantumTick.contains(p.pid)) insignias.add(Instantanea.Insignia.FIN_QUANTUM);
            if (p.suspendido()) insignias.add(Instantanea.Insignia.SUSPENDIDO);
            if (esperan.contains(p.pid)) insignias.add(Instantanea.Insignia.ESPERA_MEMORIA);
            if (p.cancelacionPendiente()) insignias.add(Instantanea.Insignia.CANCELACION_PENDIENTE);
            if (p.error() != null) insignias.add(Instantanea.Insignia.ERROR);
            int marcos = gm == null ? 0 : gm.marcosOcupados(p.pid);
            int cuota = gm != null && gm.tieneCuota(p.pid) ? gm.cuota(p.pid) : 0;
            fichas.add(new Instantanea.Proceso(p.pid, p.llegada, p.burst, p.restante(), p.prioridad, p.estado(), anterior,
                    ColorEstado.de(p.estado()), insignias, momento, motivo, p.pc(), p.quantumRestante(), p.dispositivo(),
                    p.espera(), p.cpu(), p.bloqueado(), p.pedidosES(), marcos, cuota, p.error(), p.ingresadoPorUsuario()));
        }

        Pcb enCpu = colas.enCpu();
        int quantum = enCpu == null || quantumDespacho == Integer.MAX_VALUE ? 0 : quantumDespacho;
        Instantanea.Cpu cpu = new Instantanea.Cpu(modo, pid(enCpu), pid(ejecuto), politica.nombre(), quantum,
                enCpu == null ? 0 : usado, instruccionesPorTick, despachador.despachos(), desalojos, despachador.tiempoDespacho(),
                llamadasSistema);

        List<Instantanea.FichaDispositivo> dispositivos = new ArrayList<>();
        for (Dispositivo d : Dispositivo.values()) {
            Pcb atendido = gestorES.atendiendo(d);
            SolicitudES s = atendido == null ? null : gestorES.solicitud(atendido);
            dispositivos.add(new Instantanea.FichaDispositivo(d, gestorES.velocidad(d), colas.cola(d).stream().map(p -> p.pid).toList(),
                    pid(atendido), atendido == null ? -1 : gestorES.restante(d), s == null ? null : s.operacion(),
                    atendido == null ? -1 : gestorES.trabajados(d)));
        }

        Instantanea.Pic foto = new Instantanea.Pic(pic.pendientes(), pic.enmascaradas(), pic.pilaEnServicio(), pic.atendidas(),
                pic.levantadas());
        Instantanea.Memoria memoria = gm == null ? null : new Instantanea.Memoria(gm.mapa().total(), ultimaMuestra,
                gm.estrategia().nombre(), gm.reemplazo(), gm.fallosPagina(), gm.mmu().bloque(), gm.ocupacion(), memoriaDeProcesos(gm));
        return new Instantanea(t, cpu, nuevos, colas.listos().stream().map(p -> p.pid).toList(), fichas, dispositivos,
                foto, memoria, sucesos);
    }

    /** Tabla de páginas, segmentos y cuota de cada proceso residente. */
    private Map<Integer, Instantanea.MemoriaProceso> memoriaDeProcesos(GestorMemoria gm) {
        Map<Integer, Instantanea.MemoriaProceso> r = new HashMap<>();
        for (Pcb p : procesos) {
            if (!gm.residente(p.pid)) continue;
            boolean cuota = gm.bajoDemanda() && gm.tieneCuota(p.pid);
            r.put(p.pid, new Instantanea.MemoriaProceso(p.pid, gm.tablaComprimida(p.pid), gm.segmentos(p.pid),
                    cuota ? gm.cuota(p.pid) : 0, cuota ? gm.marcosDe(p.pid) : List.of(), gm.proximaVictima(p.pid)));
        }
        return r;
    }

    private void guardar(Instantanea foto) {
        ultima = foto;
        historial.add(foto);
        if (historial.size() > capacidadHistorial) historial.remove(0);
    }

    private static int pid(Pcb p) { return p == null ? Instantanea.NINGUNO : p.pid; }

    private GestorMemoria gestorMemoriaOpcional() { return largoPlazo == null ? null : largoPlazo.gestor(); }

    private List<Pcb> listosResidentes() { return colas.listos().stream().filter(p -> !p.suspendido()).toList(); }

    private void registrar(int instante, Momento m, Pcb p, String detalle) {
        bitacora.add(new Evento(instante, m, p, detalle));
    }

    // Consultas

    public boolean terminado() { return procesos.stream().allMatch(p -> p.estado() == Estado.TERMINADO); }
    public int t() { return t; }
    public Colas colas() { return colas; }
    public List<Pcb> procesos() { return Collections.unmodifiableList(procesos); }
    public List<Evento> bitacora() { return List.copyOf(bitacora); }
    public List<Evento> eventos(Momento m) { return bitacora.stream().filter(e -> e.momento() == m).toList(); }
    public String gantt() { return gantt.toString().trim(); }
    public int desalojos() { return desalojos; }
    /** Fines de quantum acumulados. */
    public int finesDeQuantum() { return finesQuantum; }

    /**
     * Ticks de espera por falta de memoria de cada proceso (pid → ticks); no incluye las esperas por grado ni
     * por orden de llegada. Requisito: M8.
     */
    public Map<Integer, Integer> esperasPorMemoria() { return Collections.unmodifiableMap(ticksPorMemoria); }
    public Modo modo() { return modo; }
    /** Muestras de memoria, una por tick. Requisito: I6. */
    public List<GestorMemoria.Muestra> historialMemoria() { return List.copyOf(historialMemoria); }
    /** Bloque de petición del proceso bloqueado, o null. Requisito: E4. */
    public SolicitudES solicitud(Pcb p) { return gestorES.solicitud(p); }
    public ControladorInterrupciones pic() { return pic; }
    public GestorES gestorES() { return gestorES; }
    public Despachador despachador() { return despachador; }

    /** Foto del último tick cerrado. */
    public Instantanea instantanea() { return ultima; }

    /** Foto del instante indicado, si sigue en el historial. */
    public Optional<Instantanea> instantanea(int instante) {
        if (historial.isEmpty()) return Optional.empty();
        int i = instante - historial.get(0).t();          // hay una foto por instante, sin saltos
        return i < 0 || i >= historial.size() ? Optional.empty() : Optional.of(historial.get(i));
    }

    /** Fotos conservadas, de la más antigua a la más reciente. */
    public List<Instantanea> historial() { return List.copyOf(historial); }

    /**
     * Cantidad de fotos a conservar. Un tick anterior puede reconstruirse re-simulando con la misma
     * configuración, siempre que se repitan en los mismos ticks las acciones manuales.
     */
    public void limitarHistorial(int capacidad) {
        if (capacidad < 1) throw new ParametroInvalidoException("El historial debe conservar al menos 1 foto");
        capacidadHistorial = capacidad;
        while (historial.size() > capacidadHistorial) historial.remove(0);
    }

    /**
     * Modo rápido: los ticks dejan de tomar fotos y de notificar a los observadores. La última foto queda en
     * el instante en que se activó; no es reversible.
     */
    public void apagarFotos() { conFotos = false; }

    /** Gestor de memoria de la máquina, si existe. */
    public Optional<GestorMemoria> memoria() { return Optional.ofNullable(gestorMemoriaOpcional()); }

    /** Suscribe una vista que recibirá una foto al cerrar cada tick. */
    public void observar(ObservadorTick o) {
        if (o == null) throw new ParametroInvalidoException("Falta el observador");
        observadores.add(o);
    }

    public void dejarDeObservar(ObservadorTick o) { observadores.remove(o); }

    /**
     * Últimos fallos de las vistas, del más antiguo al más reciente (máximo
     * {@link #MAX_FALLOS_OBSERVADORES}).
     */
    public List<FalloObservador> fallosObservadores() { return List.copyOf(fallosObservadores); }

    /** Total de fallos de las vistas, incluidos los descartados. */
    public long totalFallosObservadores() { return totalFallosObservadores; }
}
