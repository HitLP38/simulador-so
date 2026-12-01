package pe.uni.so.es;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import pe.uni.so.excepciones.ParametroInvalidoException;
import pe.uni.so.interrupciones.ControladorInterrupciones;
import pe.uni.so.procesos.Colas;
import pe.uni.so.procesos.Pcb;

/**
 * Gestor de E/S: cada dispositivo atiende su cola FIFO de un pedido a la vez. En cada tick el pedido en
 * servicio descuenta una unidad y, al llegar a 0, el dispositivo levanta su IRQ en el PIC; el Kernel la
 * atiende al inicio del tick siguiente.
 * Un pedido sin bloque de petición registrado no avanza solo; lo cierra quien lo creó con
 * {@code Kernel.finES}.
 * Requisito: E1, E5, E6.
 */
public class GestorES {

    /** Pedido en servicio: proceso, ticks restantes y ticks trabajados. */
    private static final class Servicio {
        final Pcb proceso;
        int restante;
        int trabajados;                                              // un fin forzado no suma trabajo
        Servicio(Pcb proceso, int duracion) { this.proceso = proceso; this.restante = duracion; }
    }

    private final Colas colas;
    private final ControladorInterrupciones pic;
    private final Map<Pcb, SolicitudES> solicitudes = new HashMap<>();
    private final Map<Dispositivo, Servicio> enServicio = new EnumMap<>(Dispositivo.class);
    private final Map<Dispositivo, VelocidadDispositivo> velocidades = new EnumMap<>(Dispositivo.class);

    public GestorES(Colas colas, ControladorInterrupciones pic) {
        this.colas = colas;
        this.pic = pic;
        for (Dispositivo d : Dispositivo.values()) velocidades.put(d, VelocidadDispositivo.NORMAL);
    }

    /** Fija la velocidad del dispositivo para los pedidos que empiecen desde ahora. Requisito: G5. */
    public void fijarVelocidad(Dispositivo d, VelocidadDispositivo v) {
        if (d == null || v == null) throw new ParametroInvalidoException("Falta el dispositivo o su velocidad");
        velocidades.put(d, v);
    }

    public VelocidadDispositivo velocidad(Dispositivo d) { return velocidades.get(d); }

    /**
     * Registra el bloque de petición de un proceso ya bloqueado en la cola del dispositivo. Requisito: E4.
     */
    public void registrar(Pcb p, SolicitudES s) { solicitudes.put(p, s); }

    /**
     * Un tick de trabajo de cada dispositivo. Devuelve los dispositivos que terminaron y levantaron su IRQ.
     */
    public List<Dispositivo> avanzar() {
        List<Dispositivo> terminados = new java.util.ArrayList<>();
        for (Dispositivo d : Dispositivo.values()) {
            List<Pcb> cola = colas.cola(d);
            if (cola.isEmpty()) continue;
            Pcb primero = cola.get(0);
            Servicio s = enServicio.get(d);
            if (s == null || s.proceso != primero) {               // empieza el siguiente de la cola
                SolicitudES pedido = solicitudes.get(primero);
                if (pedido == null) continue;                        // pedido sin bloque de petición: no avanza solo
                s = new Servicio(primero, velocidades.get(d).ajustar(pedido.duracion()));
                enServicio.put(d, s);
            }
            if (s.restante == 0) continue;                           // terminado; su IRQ sigue pendiente
            s.trabajados++;
            if (--s.restante == 0) {
                pic.levantar(d.interrupcion);
                terminados.add(d);
            }
        }
        return terminados;
    }

    /**
     * Termina de inmediato el pedido en servicio y levanta la IRQ; no hace nada si ya había terminado.
     * Requisito: E9.
     */
    public void forzarFin(Dispositivo d) {
        List<Pcb> cola = colas.cola(d);
        if (cola.isEmpty()) return;
        Servicio s = enServicio.get(d);
        if (s == null || s.proceso != cola.get(0)) {
            s = new Servicio(cola.get(0), 1);
            enServicio.put(d, s);
        }
        if (s.restante == 0) return;
        s.restante = 0;
        pic.levantar(d.interrupcion);
    }

    /** Cierra el pedido atendido y libera el dispositivo para el siguiente. Requisito: E6. */
    public void completar(Pcb p) {
        solicitudes.remove(p);
        enServicio.values().removeIf(s -> s.proceso == p);
    }

    /**
     * Indica si la E/S puede seguir avanzando: hay un pedido por empezar o en curso, o una IRQ terminada y no
     * enmascarada.
     */
    public boolean ocupado() {
        for (Dispositivo d : Dispositivo.values()) {
            List<Pcb> cola = colas.cola(d);
            if (cola.isEmpty() || !solicitudes.containsKey(cola.get(0))) continue;
            if (!servicioTerminado(d) || !pic.enmascarada(d.interrupcion)) return true;
        }
        return false;
    }

    /** Indica si el pedido en servicio cumplió su duración. Requisito: E6. */
    public boolean servicioTerminado(Dispositivo d) {
        Servicio s = enServicio.get(d);
        List<Pcb> cola = colas.cola(d);
        return s != null && !cola.isEmpty() && s.proceso == cola.get(0) && s.restante == 0;
    }

    public SolicitudES solicitud(Pcb p) { return solicitudes.get(p); }

    /** Proceso atendido por el dispositivo (el primero de su cola), o null. */
    public Pcb atendiendo(Dispositivo d) {
        Servicio s = enServicio.get(d);
        List<Pcb> cola = colas.cola(d);
        return s != null && !cola.isEmpty() && s.proceso == cola.get(0) ? s.proceso : null;
    }

    /** Ticks trabajados en el pedido en servicio, o -1 si no hay ninguno. */
    public int trabajados(Dispositivo d) {
        Servicio s = enServicio.get(d);
        return s == null ? -1 : s.trabajados;
    }

    /** Ticks que faltan al pedido en servicio, o -1 si no hay ninguno. */
    public int restante(Dispositivo d) {
        Servicio s = enServicio.get(d);
        return s == null ? -1 : s.restante;
    }
}
