package pe.uni.so.sesion;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.Collections;
import pe.uni.so.configuracion.Maquina;
import pe.uni.so.excepciones.EventoInvalidoException;
import pe.uni.so.excepciones.ParametroInvalidoException;
import pe.uni.so.motor.Instantanea;
import pe.uni.so.motor.Kernel;
import pe.uni.so.procesos.CodigoError;
import pe.uni.so.procesos.CreadorProcesos;
import pe.uni.so.procesos.Estado;
import pe.uni.so.procesos.Pcb;

/**
 * Simulación abierta en el espacio de trabajo de una máquina. Distingue el instante simulado del instante
 * mirado, para que la línea de tiempo retroceda sobre el historial sin deshacer la simulación.
 * Si se pide un instante anterior al historial, vuelve a simular desde t = 0 repitiendo los ingresos y
 * errores manuales en los mismos instantes; por ser determinista, obtiene la misma foto. Independiente de
 * JavaFX.
 * Requisito: G5, P16.
 */
public class SesionSimulacion {

    /** Tope de ticks de cualquier corrida. */
    public static final int LIMITE_TICKS = 200_000;
    /** Ticks consecutivos sin progreso para declarar el atasco. */
    static final int TICKS_PARA_ATASCO = 2;

    private final Maquina maquina;
    private final Supplier<List<Pcb>> carga;
    private final List<Consumer<Instantanea>> oyentes = new ArrayList<>();
    private Kernel kernel;
    private Instantanea vista;
    private boolean atascada;
    private int ticksSinProgreso;                               // ticks consecutivos sin progreso
    private int maximoAlcanzado;                                // mayor instante simulado; se conserva al volver a simular
    /** Fines de quantum acumulados hasta cada instante (índice = t). */
    private final List<Integer> finesQuantum = new ArrayList<>(List.of(0));
    private int capacidadHistorial = Kernel.CAPACIDAD_HISTORIAL;

    /** Máximo de procesos de «Generar N». */
    public static final int MAX_GENERAR = 1_000;

    /** Origen de un ingreso con la simulación en curso. Requisito: P14, P18. */
    public enum Origen { USUARIO, SO }

    /**
     * Ingreso hecho en el instante {@code t}: un proceso manual (USUARIO) o {@code cantidad} procesos
     * aleatorios (SO). Se guarda para repetirlo al volver a simular. Requisito: P14, P18.
     */
    public record Ingreso(int t, Origen origen, int llegada, int burst, long texto, int prioridad, int cantidad) {}

    private final List<Ingreso> ingresos = new ArrayList<>();

    /**
     * Error provocado en el instante {@code t} sobre el proceso en CPU; se guarda para repetirlo al volver a
     * simular. Requisito: P9.
     */
    public record ErrorProvocado(int t, int pid, CodigoError codigo) {}

    private final List<ErrorProvocado> errores = new ArrayList<>();
    private int erroresAplicados;                               // errores provocados ya aplicados en el kernel actual
    private final RegistroProcesos registro = new RegistroProcesos();   // Gantt, bitácora y métricas
    private final RegistroES registroES = new RegistroES();             // servicios de E/S e interrupciones
    private int aplicados;                                      // ingresos ya aplicados en el kernel actual
    private CreadorProcesos creador;                            // crea los procesos de los ingresos
    private int pidBase;                                        // mayor PID de la carga inicial

    /** Sesión con el lote oficial de 20 procesos. */
    public SesionSimulacion(Maquina maquina) {
        this(maquina, () -> CreadorProcesos.loteOficial(maquina.configuracion().pagina().bytes));
    }

    /** @param carga proveedor de una carga nueva en cada llamada, necesaria para reiniciar */
    public SesionSimulacion(Maquina maquina, Supplier<List<Pcb>> carga) {
        if (maquina == null) throw new ParametroInvalidoException("Falta la máquina de la sesión");
        if (carga == null) throw new ParametroInvalidoException("Falta la carga de la sesión");
        this.maquina = maquina;
        this.carga = carga;
        kernel = crearKernel();
        vista = kernel.instantanea();
        registro.registrar(vista);
        registroES.registrar(vista);
    }

    private Kernel crearKernel() {
        finesQuantum.clear();                                       // el acumulado se recalcula al volver a simular
        finesQuantum.add(0);
        registro.reiniciar();
        registroES.reiniciar();
        List<Pcb> procesos = carga.get();
        Kernel k = maquina.configuracion().crearKernel(procesos);
        k.limitarHistorial(capacidadHistorial);
        pidBase = procesos.stream().mapToInt(p -> p.pid).max().orElse(0);
        creador = nuevoCreador();
        aplicados = 0;
        erroresAplicados = 0;
        return k;
    }

    /** Los PID de los ingresos continúan los de la carga; la semilla es la de la máquina. */
    private CreadorProcesos nuevoCreador() {
        return new CreadorProcesos(maquina.configuracion().semilla(), maquina.configuracion().pagina().bytes, pidBase + 1);
    }

    /** Cantidad de fotos que conserva la línea de tiempo; se mantiene al reiniciar o volver a simular. */
    public void limitarHistorial(int capacidad) {
        kernel.limitarHistorial(capacidad);                 // valida la capacidad
        capacidadHistorial = capacidad;
        if (kernel.instantanea(vista.t()).isEmpty()) {             // si la foto mirada salió del historial,
            vista = kernel.instantanea();                           // se muestra la última
            avisar();
        }
    }

    // Consultas

    public Maquina maquina() { return maquina; }

    /** Foto que se está mirando. */
    public Instantanea vista() { return vista; }

    /** Instante simulado. */
    public int tActual() { return kernel.t(); }

    /** Indica si la foto mirada es la última simulada. */
    public boolean enVivo() { return vista.t() == kernel.t(); }

    /** Indica si terminaron todos los procesos. */
    public boolean terminada() { return kernel.terminado(); }

    /**
     * Indica si la simulación ya no puede progresar: no hay trabajo posible y quedan procesos sin terminar, o
     * se alcanzó {@link #LIMITE_TICKS}.
     */
    public boolean atascada() { return atascada; }

    /** Mayor instante simulado en la sesión; volver a simular no lo reduce y reiniciar lo devuelve a 0. */
    public int maximoAlcanzado() { return maximoAlcanzado; }

    /** Fines de quantum acumulados hasta el instante t. */
    public int finesDeQuantum(int t) {
        if (t < 0) throw new ParametroInvalidoException("El instante no puede ser negativo (" + t + ")");
        return finesQuantum.get(Math.min(t, finesQuantum.size() - 1));
    }

    /** Registro de la vista de procesos, recortado a la foto mirada. Requisito: P1, P6, P16. */
    public RegistroProcesos registro() { return registro; }

    /**
     * Registro de servicios de E/S e interrupciones, recortado a la foto mirada. Requisito: E1, E6, I3, I4.
     */
    public RegistroES registroES() { return registroES; }

    /** Ingresos de la sesión, en orden. */
    public List<Ingreso> ingresos() { return Collections.unmodifiableList(ingresos); }

    /** Indica si se pueden ingresar procesos: solo en el instante simulado. */
    public boolean puedeIngresar() { return enVivo(); }

    /** Indica si se puede provocar un error: en el instante simulado y con un proceso en CPU. */
    public boolean puedeProvocarError() { return enVivo() && !vista.cpu().libre() && !terminada(); }

    /** Errores provocados en la sesión, en orden. */
    public List<ErrorProvocado> erroresProvocados() { return Collections.unmodifiableList(errores); }

    /** Indica si se puede avanzar desde la foto mirada. */
    public boolean puedeAvanzar() { return !enVivo() || (!terminada() && !atascada); }

    /** Instante de la foto más antigua del historial. */
    public int primerTickEnHistorial() { return kernel.historial().get(0).t(); }

    // Navegación

    /**
     * Avanza {@code n} instantes: primero recorre las fotos ya tomadas y luego simula ticks nuevos. Se
     * detiene si la simulación terminó o se atascó.
     * @return cantidad de instantes avanzados
     */
    public int avanzar(int n) {
        if (n < 1) throw new ParametroInvalidoException("Se avanza al menos 1 tick (" + n + ")");
        int hechos = 0;
        while (hechos < n) {
            if (!enVivo()) {
                vista = kernel.instantanea(vista.t() + 1).orElseGet(kernel::instantanea);
            } else {
                if (terminada() || atascada) break;
                simularUnTick();
            }
            hechos++;
        }
        if (hechos > 0) avisar();
        return hechos;
    }

    /** Retrocede {@code n} instantes, sin pasar de t = 0. */
    public void retroceder(int n) {
        if (n < 1) throw new ParametroInvalidoException("Se retrocede al menos 1 tick (" + n + ")");
        irA(Math.max(0, vista.t() - n));
    }

    /**
     * Muestra la foto del instante {@code t}: la toma del historial, simula hasta él o vuelve a simular desde
     * 0.
     */
    public void irA(int t) {
        if (t < 0) throw new ParametroInvalidoException("El instante no puede ser negativo (" + t + ")");
        if (t > kernel.t()) {
            vista = kernel.instantanea();
            while (kernel.t() < t && !terminada() && !atascada) simularUnTick();
        } else {
            var guardada = kernel.instantanea(t);
            if (guardada.isPresent()) vista = guardada.get();
            else {                                           // anterior al historial: volver a simular
                kernel = crearKernel();
                aplicarPendientes();                         // ingresos del instante 0
                registro.registrar(kernel.instantanea());
                registroES.registrar(kernel.instantanea());
                atascada = false;
                ticksSinProgreso = 0;
                while (kernel.t() < t && !atascada) simularUnTick();
                vista = kernel.instantanea();
            }
        }
        avisar();
    }

    // Ingreso de procesos

    /**
     * Ingreso manual con la simulación en curso; el proceso entra en su instante de llegada. Requisito: P18.
     * @return PID asignado
     */
    public int ingresarManual(int llegada, int burst, long texto, int prioridad) {
        return ingresar(new Ingreso(kernel.t(), Origen.USUARIO, llegada, burst, texto, prioridad, 1)).get(0);
    }

    /**
     * «Generar N» con la simulación en curso: N procesos aleatorios con llegadas de Poisson desde el tick
     * siguiente. Requisito: P14.
     * @return PID asignados
     */
    public List<Integer> generar(int n) {
        if (n < 1 || n > MAX_GENERAR)
            throw new ParametroInvalidoException("Se generan entre 1 y " + MAX_GENERAR + " procesos (" + n + ")");
        return ingresar(new Ingreso(kernel.t(), Origen.SO, kernel.t() + 1, 0, 0, 0, n));
    }

    private List<Integer> ingresar(Ingreso ingreso) {
        if (!puedeIngresar())
            throw new EventoInvalidoException("Para ingresar procesos vuelve al instante simulado (t = " + kernel.t() + ")");
        if (ingreso.llegada() < kernel.t())
            throw new ParametroInvalidoException("La llegada debe ser ≥ " + kernel.t() + ", el instante actual (" + ingreso.llegada() + ")");
        List<Pcb> nuevos;
        try {
            nuevos = crear(ingreso);
            List<Pcb> todos = new ArrayList<>();                // los terminados ya no ocupan marcos
            for (Pcb p : kernel.procesos()) if (p.estado() != Estado.TERMINADO) todos.add(p);
            todos.addAll(nuevos);
            List<String> errores = maquina.configuracion().problemas(todos);
            if (!errores.isEmpty()) throw new ParametroInvalidoException(String.join("; ", errores));
        } catch (RuntimeException e) {
            reconstruirCreador();                               // restaura el estado del creador
            throw e;
        }
        descartarFuturo();
        ingresos.add(ingreso);
        aplicados++;
        kernel.ingresar(nuevos);
        registro.registrar(kernel.instantanea());           // los nuevos aparecen en el Gantt
        registroES.registrar(kernel.instantanea());
        maximoAlcanzado = kernel.t();                           // el futuro cambia: la línea de tiempo llega hasta aquí
        atascada = false;
        ticksSinProgreso = 0;
        vista = kernel.instantanea();
        avisar();
        return nuevos.stream().map(p -> p.pid).toList();
    }

    // Error provocado

    /**
     * Provoca un error en el proceso en CPU: falla en su próxima instrucción con el código dado (E01, E02 o
     * E03). Requisito: P9.
     * @return PID del proceso que fallará
     */
    public int provocarError(CodigoError codigo) {
        if (!enVivo())
            throw new EventoInvalidoException("Para provocar un error vuelve al instante simulado (t = " + kernel.t() + ")");
        int pid = kernel.provocarError(codigo).pid;              // valida que la CPU esté ocupada y el código sea E01–E03
        descartarFuturo();
        errores.add(new ErrorProvocado(kernel.t(), pid, codigo));
        erroresAplicados++;
        maximoAlcanzado = kernel.t();                           // el futuro cambia: la línea de tiempo llega hasta aquí
        atascada = false;
        ticksSinProgreso = 0;
        vista = kernel.instantanea();
        avisar();
        return pid;
    }

    /** Descarta las acciones manuales posteriores al instante actual. */
    private void descartarFuturo() {
        ingresos.subList(aplicados, ingresos.size()).clear();
        errores.subList(erroresAplicados, errores.size()).clear();
    }

    private List<Pcb> crear(Ingreso i) {
        if (i.origen() == Origen.SO) return creador.aleatorios(i.cantidad(), i.llegada());
        Pcb p = creador.crear(i.llegada(), i.burst(), i.texto(), CreadorProcesos.DATOS_MANUAL, CreadorProcesos.HEAP_MANUAL, i.prioridad());
        p.marcarIngresadoPorUsuario();
        return List.of(p);
    }

    /** Reconstruye el creador repitiendo los ingresos aplicados. */
    private void reconstruirCreador() {
        creador = nuevoCreador();
        for (int i = 0; i < aplicados; i++) crear(ingresos.get(i));
    }

    /** Repite los ingresos y errores provocados hasta el instante del kernel. */
    private void aplicarPendientes() {
        while (aplicados < ingresos.size() && ingresos.get(aplicados).t() <= kernel.t()) {
            kernel.ingresar(crear(ingresos.get(aplicados)));
            aplicados++;
        }
        while (erroresAplicados < errores.size() && errores.get(erroresAplicados).t() <= kernel.t()) {
            ErrorProvocado e = errores.get(erroresAplicados);
            Pcb p = kernel.provocarError(e.codigo());              // misma simulación, mismo proceso en CPU
            if (p.pid != e.pid())
                throw new EventoInvalidoException("Al repetir el error de t = " + e.t() + " la CPU tiene a " + p + " y no a P" + e.pid());
            erroresAplicados++;
        }
    }

    /** Simula hasta que todos terminen o la simulación se atasque, y muestra la última foto. */
    public void hastaElFinal() {
        vista = kernel.instantanea();
        while (!terminada() && !atascada) simularUnTick();
        avisar();
    }

    /** Vuelve a t = 0 con la misma máquina y la carga original, sin los ingresos. */
    public void reiniciar() {
        ingresos.clear();
        errores.clear();
        kernel = crearKernel();
        registro.registrar(kernel.instantanea());
        registroES.registrar(kernel.instantanea());
        atascada = false;
        ticksSinProgreso = 0;
        maximoAlcanzado = 0;
        vista = kernel.instantanea();
        avisar();
    }

    private void simularUnTick() {
        if (kernel.t() >= LIMITE_TICKS) {
            atascada = true;
            return;
        }
        kernel.paso();
        aplicarPendientes();                                    // ingresos de este instante
        vista = kernel.instantanea();
        registro.registrar(vista);
        registroES.registrar(vista);
        maximoAlcanzado = Math.max(maximoAlcanzado, kernel.t());
        long fines = vista.procesos().stream().filter(p -> p.tiene(Instantanea.Insignia.FIN_QUANTUM)).count();
        finesQuantum.add(finesQuantum.get(finesQuantum.size() - 1) + (int) fines);
        // Se requieren dos ticks sin progreso: al terminar un proceso, el que espera en Nuevo entra recién en
        // el tick siguiente.
        ticksSinProgreso = sinProgresoPosible(vista) ? ticksSinProgreso + 1 : 0;
        atascada = ticksSinProgreso >= TICKS_PARA_ATASCO;
    }

    /** CPU libre, sin listos, sin E/S ni interrupciones pendientes y sin llegadas futuras. */
    static boolean sinProgresoPosible(Instantanea f) {
        if (f.terminada()) return false;
        if (!f.cpu().libre() || !f.listos().isEmpty() || !f.pic().pendientes().isEmpty()) return false;
        boolean dispositivosOcupados = f.dispositivos().stream().anyMatch(d -> !d.libre() || !d.cola().isEmpty());
        boolean llegadasFuturas = f.procesos().stream().anyMatch(p -> p.estado() == Estado.NUEVO && p.llegada() >= f.t());
        boolean bloqueados = f.procesos().stream().anyMatch(p -> p.estado() == Estado.BLOQUEADO);
        return !dispositivosOcupados && !llegadasFuturas && !bloqueados && f.procesos().stream()
                .noneMatch(p -> p.estado() == Estado.LISTO);
    }

    // Oyentes

    /** Suscribe a la interfaz, que recibe la foto mirada cada vez que cambia. */
    public void alCambiar(Consumer<Instantanea> oyente) {
        if (oyente == null) throw new ParametroInvalidoException("Falta el oyente");
        oyentes.add(oyente);
    }

    private void avisar() { for (Consumer<Instantanea> o : List.copyOf(oyentes)) o.accept(vista); }
}
