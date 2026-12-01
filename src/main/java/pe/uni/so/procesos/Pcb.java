package pe.uni.so.procesos;

import java.util.List;
import java.util.Optional;
import pe.uni.so.es.Dispositivo;
import pe.uni.so.excepciones.EventoInvalidoException;
import pe.uni.so.excepciones.ParametroInvalidoException;
import pe.uni.so.excepciones.TransicionInvalidaException;
import pe.uni.so.memoria.EspacioProceso;

/**
 * Bloque de control de proceso. Su disposición en memoria se define en {@link CampoPcb} y
 * {@link #leer(CampoPcb)} devuelve el valor de cada campo.
 * Requisito: P3.
 */
public class Pcb {
    public enum Tipo { USUARIO, SISTEMA }

    /** El campo BURST guarda el total y el restante en 16 bits cada uno. */
    public static final int BURST_MAXIMO = 0xFFFF;

    public final int pid;
    public final int llegada;
    public final int burst;
    public final int prioridad;      // menor número, mayor prioridad
    public final int memoria;        // memoria residente en unidades del simulador
    private final int ppid = 1;      // todo proceso de usuario depende de init (PID 1)
    private final Tipo tipo = Tipo.USUARIO;

    private Estado estado = Estado.NUEVO;
    private int restante;
    private int pc;                  // contador de programa: avanza 4 bytes por instrucción
    private int inicio = -1, fin = -1, espera = 0, cpu = 0, bloqueado = 0;
    private int pedidosES, interrupciones;   // pedidos de E/S pendientes e interrupciones propias
    private CodigoError error;              // null si terminó normalmente
    private int falloEn;                    // instrucción en la que ocurre la excepción; 0 si no falla
    private CodigoError codigoFallo;        // código de esa excepción
    private boolean excepcion;              // la excepción ocurrió en el último tick
    private List<PedidoES> planES = List.of();   // pedidos de E/S planificados, en orden
    private int siguientePedido;
    private double avance;                  // fracción de instrucción acumulada con una CPU lenta
    private EspacioProceso espacio;         // segmentos del proceso; null sin gestor de memoria
    private boolean cancelacionPendiente;   // señal CANCELAR pendiente
    private int quantumRestante;
    private Dispositivo dispositivo;  // dispositivo por el que espera; null si no espera E/S
    private boolean suspendido;      // en swap: atributo de Listo o Bloqueado, no un estado adicional
    private boolean ingresadoPorUsuario;   // ingresado por el usuario

    public Pcb(int pid, int llegada, int burst, int prioridad, int memoria) {
        if (burst <= 0 || burst > BURST_MAXIMO)
            throw new ParametroInvalidoException("P" + pid + ": el burst debe estar entre 1 y " + BURST_MAXIMO + " (" + burst + ")");
        if (memoria < 0) throw new ParametroInvalidoException("P" + pid + ": memoria negativa (" + memoria + ")");
        this.pid = pid; this.llegada = llegada; this.burst = burst; this.prioridad = prioridad;
        this.memoria = memoria;
        this.restante = burst;
    }

    public Pcb(int pid, int llegada, int burst, int prioridad) { this(pid, llegada, burst, prioridad, 0); }

    public Pcb(int pid, int llegada, int burst) { this(pid, llegada, burst, 0); }

    /** Marca el proceso como ingresado por el usuario. Requisito: P18. */
    public void marcarIngresadoPorUsuario() { ingresadoPorUsuario = true; }

    /** Indica si lo ingresó el usuario; si no, lo creó el sistema. */
    public boolean ingresadoPorUsuario() { return ingresadoPorUsuario; }

    /** Único punto de cambio de estado; rechaza las transiciones no permitidas. */
    public void pasarA(Estado destino) {
        if (!estado.puedePasarA(destino)) throw new TransicionInvalidaException(pid, estado, destino);
        estado = destino;
    }

    /** Ejecuta una instrucción. */
    public void ejecutarInstruccion() { usarCpu(1); }

    /**
     * Ejecuta un tick a la velocidad dada (instrucciones por tick) y devuelve las instrucciones completadas.
     * La fracción de instrucción pendiente forma parte del contexto: se conserva si el proceso es expropiado.
     * Las instrucciones no usadas por llegar a un pedido de E/S se descartan.
     * Requisito: G5.
     */
    public int ejecutarTick(double instruccionesPorTick) {
        if (!(instruccionesPorTick > 0) || Double.isInfinite(instruccionesPorTick))
            throw new ParametroInvalidoException("La velocidad de la CPU debe ser > 0 instrucciones por tick");
        excepcion = false;
        avance += instruccionesPorTick;
        int n = (int) Math.min(Math.min(Math.floor(avance), restante), hastaSiguientePedido());   // no se salta un pedido de E/S
        avance -= Math.floor(avance);   // se descarta lo no usado; solo queda la fracción
        if (falloEn > 0 && ejecutadas() + n >= falloEn) {   // la instrucción falloEn no se completa: excepción
            n = falloEn - 1 - ejecutadas();
            excepcion = true;
            avance = 0;
        }
        usarCpu(n);
        if (restante == 0) avance = 0;
        return n;
    }

    /**
     * Cuenta un tick de CPU y completa {@code instrucciones}. El contador mide ticks, no instrucciones, para
     * que se cumpla retorno = CPU + espera + bloqueado.
     */
    public void usarCpu(int instrucciones) {
        if (instrucciones < 0 || instrucciones > restante)
            throw new ParametroInvalidoException(this + ": no puede ejecutar " + instrucciones + " instrucciones (le quedan " + restante + ")");
        restante -= instrucciones;
        pc += 4 * instrucciones;
        cpu++;
    }

    /** Swap-out: el planificador de mediano plazo saca al proceso de memoria. Requisito: P5. */
    public void suspender() {
        if (suspendido || (estado != Estado.LISTO && estado != Estado.BLOQUEADO))
            throw new EventoInvalidoException("No se puede suspender " + this + " en estado " + estado);
        suspendido = true;
    }

    /** Swap-in: el proceso vuelve a memoria y puede competir por la CPU. Requisito: P5. */
    public void reanudar() {
        if (!suspendido) throw new EventoInvalidoException(this + " no está suspendido");
        suspendido = false;
    }

    public void marcarInicio(int t) { if (inicio < 0) inicio = t; }
    public void marcarFin(int t) { fin = t; }
    public void sumarEspera() { espera++; }
    public void sumarBloqueado() { bloqueado++; }
    /** Registra una llamada al sistema para pedir E/S. Requisito: E2. */
    public void registrarPedidoES() { pedidosES++; interrupciones++; }
    /** Marca la cancelación; la señal se entrega cuando el proceso vuelve a la CPU. Requisito: E9. */
    public void cancelar() {
        if (estado == Estado.TERMINADO) throw new EventoInvalidoException(this + " ya terminó");
        cancelacionPendiente = true;
    }
    public boolean cancelacionPendiente() { return cancelacionPendiente; }

    /**
     * Planifica que el proceso falle en la instrucción indicada con el código dado (E01–E03). Un fallo nuevo
     * reemplaza al anterior. Requisito: P9, P10.
     */
    public void planificarFallo(int instruccion, CodigoError codigo) {
        if (codigo == null || codigo.excepcion == null)
            throw new ParametroInvalidoException(this + ": el fallo debe ser E01, E02 o E03 (" + codigo + ")");
        if (estado == Estado.TERMINADO) throw new EventoInvalidoException(this + " ya terminó");
        if (instruccion <= ejecutadas() || instruccion > burst)
            throw new ParametroInvalidoException(this + ": la instrucción del fallo debe estar entre " + (ejecutadas() + 1)
                    + " y " + burst + " (" + instruccion + ")");
        falloEn = instruccion;
        codigoFallo = codigo;
    }

    /** Instrucción en la que fallará, o 0 si no tiene fallo planificado. */
    public int falloEn() { return falloEn; }

    /** Código del fallo planificado, o null. */
    public CodigoError codigoFallo() { return codigoFallo; }

    /** Indica si la última instrucción provocó la excepción. */
    public boolean excepcion() { return excepcion; }

    /** Registra el código de terminación por error. */
    public void registrarError(CodigoError c) { error = c; cancelacionPendiente = false; }
    public CodigoError error() { return error; }

    /** Asigna los segmentos del proceso antes de su admisión. Requisito: I1. */
    public void asignarEspacio(EspacioProceso e) {
        if (estado != Estado.NUEVO) throw new EventoInvalidoException(this + " ya fue admitido: su espacio no puede cambiar");
        espacio = e;
    }
    public EspacioProceso espacio() { return espacio; }

    /**
     * Asigna los pedidos de E/S del proceso. Los instantes deben ser distintos, crecientes y estar entre 1 y
     * burst − 1 (ecuación 5). Requisito: E2, P11.
     */
    public void asignarPlanES(List<PedidoES> plan) {
        if (estado != Estado.NUEVO) throw new EventoInvalidoException(this + " ya fue admitido: su plan de E/S no puede cambiar");
        if (plan == null) throw new ParametroInvalidoException("Falta el plan de E/S de " + this);
        int anterior = 0;
        for (PedidoES pedido : plan) {
            if (pedido == null || pedido.instante() <= anterior || pedido.instante() > burst - 1)
                throw new ParametroInvalidoException(this + ": los pedidos de E/S deben ir en instantes crecientes entre 1 y " + (burst - 1));
            anterior = pedido.instante();
        }
        planES = List.copyOf(plan);
        siguientePedido = 0;
    }

    public List<PedidoES> planES() { return planES; }

    /** Instrucciones ya ejecutadas de la ráfaga. */
    public int ejecutadas() { return burst - restante; }

    /** Pedido de E/S que corresponde ahora, si lo hay. */
    public Optional<PedidoES> pedidoDebido() {
        if (siguientePedido >= planES.size()) return Optional.empty();
        PedidoES p = planES.get(siguientePedido);
        return p.instante() == ejecutadas() ? Optional.of(p) : Optional.empty();
    }

    /** Marca como emitido el pedido de E/S actual. */
    public void marcarPedidoEmitido() {
        if (pedidoDebido().isEmpty()) throw new EventoInvalidoException(this + " no tiene un pedido de E/S pendiente de emitir");
        siguientePedido++;
    }

    /** Instrucciones que puede ejecutar antes del siguiente pedido de E/S. */
    private int hastaSiguientePedido() {
        return siguientePedido < planES.size() ? planES.get(siguientePedido).instante() - ejecutadas() : Integer.MAX_VALUE;
    }

    /** Cierra uno de sus pedidos de E/S; la IRQ de fin cuenta como interrupción propia. Requisito: E6. */
    public void completarPedidoES() {
        if (pedidosES == 0) throw new EventoInvalidoException(this + " no tiene pedidos de E/S pendientes");
        pedidosES--;
        interrupciones++;
    }
    public void fijarQuantumRestante(int q) { quantumRestante = q; }
    void esperar(Dispositivo d) { dispositivo = d; }       // usado por las colas al bloquear y al terminar la E/S

    /** Valor del campo tal como se guardaría en la PCB (32 bits). */
    public int leer(CampoPcb campo) {
        return switch (campo) {
            case PID -> pid;
            case PPID -> ppid;
            case TIPO -> tipo.ordinal();
            case ESTADO -> estado.ordinal();
            case PC -> pc;
            case BURST -> burst << 16 | restante;          // 16 bits altos: total; bajos: restante
            case PRIORIDAD -> prioridad;
            case QUANTUM_RESTANTE -> quantumRestante;
            case LLEGADA -> llegada;
            case PRIMERA_CPU -> inicio;
            case FIN -> fin;
            case CPU -> cpu;
            case ESPERA -> espera;
            case BLOQUEADO -> bloqueado;
            case DISPOSITIVO -> dispositivo == null ? -1 : dispositivo.ordinal();
            // campos reservados
            case PEDIDOS_ES -> pedidosES;
            case ERROR_E_INTERRUPCIONES -> (error == null ? 0 : error.numero) << 16 | (interrupciones & 0xFFFF);
            case REGISTROS, SP, TABLA_PAGINAS, SEGMENTOS, MARCOS -> 0;
        };
    }

    public Estado estado() { return estado; }
    public boolean suspendido() { return suspendido; }
    public int restante() { return restante; }
    public int pc() { return pc; }
    public int inicio() { return inicio; }
    public int fin() { return fin; }
    public int espera() { return espera; }
    public int cpu() { return cpu; }
    public int bloqueado() { return bloqueado; }
    public int pedidosES() { return pedidosES; }
    public int interrupciones() { return interrupciones; }
    public int quantumRestante() { return quantumRestante; }
    public Dispositivo dispositivo() { return dispositivo; }
    public int ppid() { return ppid; }
    public Tipo tipo() { return tipo; }

    // Indicadores de planificación
    public int retorno() { return fin - llegada; }
    public int respuesta() { return inicio - llegada; }

    @Override public String toString() { return "P" + pid; }
}
