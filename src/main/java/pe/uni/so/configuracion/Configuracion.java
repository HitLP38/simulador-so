package pe.uni.so.configuracion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import pe.uni.so.es.Dispositivo;
import pe.uni.so.es.VelocidadDispositivo;
import pe.uni.so.excepciones.ParametroInvalidoException;
import pe.uni.so.memoria.EspacioProceso;
import pe.uni.so.memoria.EstrategiaAsignacion;
import pe.uni.so.memoria.GestorMemoria;
import pe.uni.so.memoria.Reemplazo;
import pe.uni.so.motor.Kernel;
import pe.uni.so.procesos.ModuloErrores;
import pe.uni.so.planificacion.Fcfs;
import pe.uni.so.planificacion.PlanificadorLargoPlazo;
import pe.uni.so.planificacion.PoliticaPlanificacion;
import pe.uni.so.planificacion.Prioridad;
import pe.uni.so.planificacion.RoundRobin;
import pe.uni.so.planificacion.Sjf;
import pe.uni.so.planificacion.Srtf;
import pe.uni.so.procesos.Pcb;

/**
 * Características de la máquina simulada. Cada parámetro solo admite valores válidos: la RAM y la página son
 * potencias de 2 y el resto tiene un rango. Se modela un solo procesador; de la CPU solo se configura la
 * velocidad.
 * Requisito: G5.
 * @param ram memoria principal
 * @param pagina tamaño de página y de marco
 * @param cpu velocidad del procesador
 * @param politica política de planificación de corto plazo
 * @param quantum quantum de Round Robin, en ticks
 * @param costoDespacho costo de cada cambio de contexto, en ms
 * @param grado grado de multiprogramación
 * @param estrategia estrategia de asignación de huecos
 * @param carga carga total o paginación bajo demanda
 * @param reemplazo algoritmo de reemplazo de páginas (solo bajo demanda)
 * @param dispositivos velocidad de cada dispositivo
 * @param semilla semilla del generador aleatorio
 */
public record Configuracion(Ram ram, Pagina pagina, Cpu cpu,
                            Politica politica, int quantum, double costoDespacho, int grado,
                            Estrategia estrategia, Carga carga, Reemplazo reemplazo,
                            Map<Dispositivo, VelocidadDispositivo> dispositivos, long semilla) {

    public static final int QUANTUM_MINIMO = 1, QUANTUM_MAXIMO = 20;
    public static final int GRADO_MINIMO = 1, GRADO_MAXIMO = 50;
    public static final double COSTO_MAXIMO = 1.0, PASO_COSTO = 0.1;

    /** Memoria principal: potencias de 2 hasta 4 GiB, límite de las direcciones de 32 bits. */
    public enum Ram {
        MIB_128("128 MiB", 128L << 20), MIB_256("256 MiB", 256L << 20), MIB_512("512 MiB", 512L << 20),
        GIB_1("1 GiB", 1L << 30), GIB_2("2 GiB", 2L << 30), GIB_4("4 GiB", 4L << 30);

        public final String etiqueta;
        public final long bytes;

        Ram(String etiqueta, long bytes) { this.etiqueta = etiqueta; this.bytes = bytes; }

        @Override public String toString() { return etiqueta; }
    }

    /** Tamaño de página y de marco: potencias de 2 entre 32 KiB y 2 MiB. Requisito: I2. */
    public enum Pagina {
        KIB_32("32 KiB", 32L << 10), KIB_64("64 KiB", 64L << 10), KIB_128("128 KiB", 128L << 10),
        KIB_256("256 KiB", 256L << 10), KIB_512("512 KiB", 512L << 10),
        MIB_1("1 MiB", 1L << 20), MIB_2("2 MiB", 2L << 20);

        public final String etiqueta;
        public final long bytes;

        Pagina(String etiqueta, long bytes) { this.etiqueta = etiqueta; this.bytes = bytes; }

        @Override public String toString() { return etiqueta; }
    }

    /** Velocidad de la CPU: instrucciones ejecutadas por tick (1 GHz equivale a 1). */
    public enum Cpu {
        MHZ_500("500 MHz", 0.5), GHZ_1("1 GHz", 1), GHZ_2("2 GHz", 2), GHZ_3("3 GHz", 3);

        public final String etiqueta;
        public final double instruccionesPorTick;

        Cpu(String etiqueta, double instruccionesPorTick) { this.etiqueta = etiqueta; this.instruccionesPorTick = instruccionesPorTick; }

        @Override public String toString() { return etiqueta; }
    }

    public enum Politica {
        FCFS("FCFS"), SJF("SJF"), SRTF("SRTF"), PRIORIDAD("Prioridad (no expropiativa)"),
        PRIORIDAD_EXPROPIATIVA("Prioridad (expropiativa)"), ROUND_ROBIN("Round Robin");

        public final String etiqueta;

        Politica(String etiqueta) { this.etiqueta = etiqueta; }

        /** Indica si la política usa quantum (solo Round Robin). */
        public boolean usaQuantum() { return this == ROUND_ROBIN; }

        @Override public String toString() { return etiqueta; }
    }

    public enum Estrategia {
        PRIMER_AJUSTE("Primer ajuste"), MEJOR_AJUSTE("Mejor ajuste"), PEOR_AJUSTE("Peor ajuste");

        public final String etiqueta;

        Estrategia(String etiqueta) { this.etiqueta = etiqueta; }

        @Override public String toString() { return etiqueta; }
    }

    public enum Carga {
        TOTAL("Carga total"), BAJO_DEMANDA("Paginación bajo demanda");

        public final String etiqueta;

        Carga(String etiqueta) { this.etiqueta = etiqueta; }

        /** Indica si la carga usa algoritmo de reemplazo (solo paginación bajo demanda). */
        public boolean usaReemplazo() { return this == BAJO_DEMANDA; }

        @Override public String toString() { return etiqueta; }
    }

    public Configuracion {
        exigir(ram, "la RAM");
        exigir(pagina, "el tamaño de página");
        exigir(cpu, "la velocidad de la CPU");
        exigir(politica, "la política de planificación");
        exigir(estrategia, "la estrategia de asignación");
        exigir(carga, "el tipo de carga");
        exigir(reemplazo, "el algoritmo de reemplazo");
        if (quantum < QUANTUM_MINIMO || quantum > QUANTUM_MAXIMO)
            throw new ParametroInvalidoException("El quantum debe estar entre " + QUANTUM_MINIMO + " y " + QUANTUM_MAXIMO + " ticks (" + quantum + ")");
        if (!(costoDespacho >= 0 && costoDespacho <= COSTO_MAXIMO) || Math.abs(costoDespacho * 10 - Math.round(costoDespacho * 10)) > 1e-9)
            throw new ParametroInvalidoException("El costo del cambio de contexto va de 0 a 1 ms en pasos de 0,1 (" + costoDespacho + ")");
        if (grado < GRADO_MINIMO || grado > GRADO_MAXIMO)
            throw new ParametroInvalidoException("El grado de multiprogramación debe estar entre " + GRADO_MINIMO + " y " + GRADO_MAXIMO + " (" + grado + ")");
        if (semilla < 0) throw new ParametroInvalidoException("La semilla debe ser ≥ 0 (" + semilla + ")");
        if (dispositivos == null) throw new ParametroInvalidoException("Falta la velocidad de los dispositivos");
        Map<Dispositivo, VelocidadDispositivo> copia = new EnumMap<>(Dispositivo.class);
        for (Dispositivo d : Dispositivo.values()) {
            VelocidadDispositivo v = dispositivos.get(d);
            if (v == null) throw new ParametroInvalidoException("Falta la velocidad del dispositivo " + d);
            copia.put(d, v);
        }
        dispositivos = Collections.unmodifiableMap(copia);
    }

    private static void exigir(Object valor, String que) {
        if (valor == null) throw new ParametroInvalidoException("Falta " + que);
    }

    /** Asigna la misma velocidad a todos los dispositivos. */
    public static Map<Dispositivo, VelocidadDispositivo> dispositivos(VelocidadDispositivo v) {
        Map<Dispositivo, VelocidadDispositivo> m = new EnumMap<>(Dispositivo.class);
        for (Dispositivo d : Dispositivo.values()) m.put(d, v);
        return m;
    }

    /**
     * Máquina por defecto: 1 GiB, páginas de 64 KiB, CPU de 1 GHz, Round Robin con q = 4, cambio de contexto
     * de 0,1 ms, grado 10, primer ajuste, carga total, reemplazo LRU y semilla 42.
     */
    public static Configuracion porDefecto() {
        return new Configuracion(Ram.GIB_1, Pagina.KIB_64, Cpu.GHZ_1, Politica.ROUND_ROBIN, 4, 0.1, 10,
                Estrategia.PRIMER_AJUSTE, Carga.TOTAL, Reemplazo.LRU, dispositivos(VelocidadDispositivo.NORMAL), 42);
    }

    /** Cantidad de marcos de la RAM (RAM / tamaño de página). */
    public int marcos() { return (int) (ram.bytes / pagina.bytes); }

    /** Advertencias que no impiden iniciar la máquina. */
    public List<String> advertencias() {
        List<String> avisos = new ArrayList<>();
        if (ram == Ram.MIB_128) avisos.add("Máquina modesta: con 128 MiB la memoria se agota con cargas grandes");
        if (cpu == Cpu.MHZ_500) avisos.add("CPU lenta: cada instrucción tarda 2 ticks");
        if (dispositivos.containsValue(VelocidadDispositivo.LENTO)) avisos.add("Hay dispositivos lentos: cada E/S en ellos tarda el doble");
        return avisos;
    }

    /**
     * Problemas que impiden simular la carga en esta máquina: procesos sin espacio, con otro tamaño de
     * página, mayores que la RAM o, bajo demanda, sin al menos un marco.
     */
    public List<String> problemas(List<Pcb> procesos) {
        List<String> errores = new ArrayList<>();
        if (procesos == null || procesos.isEmpty()) {
            errores.add("No hay procesos para simular");
            return errores;
        }
        for (Pcb p : procesos) {
            EspacioProceso e = p.espacio();
            if (e == null) errores.add(p + " no tiene espacio de proceso");
            else if (e.bloque() != pagina.bytes) errores.add(p + " usa páginas de " + e.bloque() / 1024 + " KiB y la máquina de " + pagina);
            else if (e.paginasTotales() > marcos()) errores.add(p + " necesita " + e.paginasTotales() + " páginas y la RAM tiene " + marcos() + " marcos");
        }
        if (carga.usaReemplazo() && procesos.size() > marcos())
            errores.add("Con paginación bajo demanda hace falta al menos 1 marco por proceso (" + procesos.size() + " procesos, " + marcos() + " marcos)");
        return errores;
    }

    /**
     * Cantidad de procesos de la carga que pueden estar residentes a la vez.
     * Requisito: G5, I6.
     * @param procesos procesos de la carga
     * @param porGrado límite por grado de multiprogramación
     * @param porRam procesos que caben a la vez en la RAM, en orden de llegada
     * @param simultaneos menor de los dos límites
     * @param enEspera procesos que esperarían en Nuevo si llegaran todos juntos
     */
    public record Capacidad(int procesos, int porGrado, int porRam, int simultaneos, int enEspera) {
        public String resumen() {
            String limite = simultaneos == procesos ? "todos caben" : porGrado <= porRam ? "limita el grado" : "limita la RAM";
            return "Caben " + simultaneos + " de " + procesos + " a la vez (grado " + porGrado + ", RAM " + porRam + "; " + limite + ")"
                    + (enEspera > 0 ? ". Si llegan todos juntos, " + enEspera + " esperan en Nuevo" : "");
        }
    }

    /** Resumen de capacidad previo a la simulación. */
    public Capacidad capacidad(List<Pcb> procesos) {
        List<Pcb> validos = procesos == null ? List.of() : procesos.stream()
                .filter(p -> p.espacio() != null && p.espacio().bloque() == pagina.bytes)
                .sorted(Comparator.comparingInt(p -> p.llegada)).toList();
        int porRam;
        if (carga.usaReemplazo()) porRam = Math.min(marcos(), validos.size());
        else {
            long usados = 0;
            porRam = 0;
            for (Pcb p : validos) {
                int k = GestorMemoria.paginasIniciales(p.espacio());
                if (usados + k > marcos()) break;
                usados += k;
                porRam++;
            }
        }
        int simultaneos = Math.min(Math.min(grado, porRam), validos.size());
        return new Capacidad(validos.size(), grado, porRam, simultaneos, validos.size() - simultaneos);
    }

    public PoliticaPlanificacion crearPolitica() {
        return switch (politica) {
            case FCFS -> new Fcfs();
            case SJF -> new Sjf();
            case SRTF -> new Srtf();
            case PRIORIDAD -> new Prioridad(false);
            case PRIORIDAD_EXPROPIATIVA -> new Prioridad(true);
            case ROUND_ROBIN -> new RoundRobin(quantum);
        };
    }

    public EstrategiaAsignacion crearEstrategia() {
        return switch (estrategia) {
            case PRIMER_AJUSTE -> EstrategiaAsignacion.primerAjuste();
            case MEJOR_AJUSTE -> EstrategiaAsignacion.mejorAjuste();
            case PEOR_AJUSTE -> EstrategiaAsignacion.peorAjuste();
        };
    }

    public GestorMemoria crearGestorMemoria() {
        return new GestorMemoria(marcos(), pagina.bytes, crearEstrategia(), carga.usaReemplazo() ? reemplazo : null);
    }

    /** Crea el Kernel de esta máquina con la carga dada, después de validar que la carga quepa. */
    public Kernel crearKernel(List<Pcb> procesos) {
        List<String> errores = problemas(procesos);
        if (!errores.isEmpty()) throw new ParametroInvalidoException("No se puede iniciar la máquina: " + String.join("; ", errores));
        PlanificadorLargoPlazo largoPlazo = new PlanificadorLargoPlazo(crearGestorMemoria(), grado);
        Kernel k = new Kernel(crearPolitica(), procesos, largoPlazo, costoDespacho, cpu.instruccionesPorTick, dispositivos);
        k.activarErrores(new ModuloErrores(semilla));      // el módulo de errores hace fallar al 0,5 % de los procesos (ecuación 7)
        return k;
    }
}
