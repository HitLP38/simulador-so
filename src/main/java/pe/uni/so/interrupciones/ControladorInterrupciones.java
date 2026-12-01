package pe.uni.so.interrupciones;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pe.uni.so.excepciones.EventoInvalidoException;

/**
 * Controlador programable de interrupciones (PIC 8259). Atiende solo interrupciones de hardware, que son
 * asíncronas.
 * Registros: IRR (pendientes), IMR (enmascaradas) e ISR (en servicio, pila que permite el anidamiento). La
 * prioridad es fija: menor número de IRQ, mayor prioridad. Las excepciones y la llamada 0x80 son síncronas y
 * no pasan por el PIC.
 * Requisito: P2.
 */
public class ControladorInterrupciones {
    private static final Comparator<TipoInterrupcion> POR_PRIORIDAD = Comparator.comparingInt(ControladorInterrupciones::irq);

    private final Set<TipoInterrupcion> irr = EnumSet.noneOf(TipoInterrupcion.class);
    private final Set<TipoInterrupcion> imr = EnumSet.noneOf(TipoInterrupcion.class);
    private final Deque<TipoInterrupcion> isr = new ArrayDeque<>();
    private final Map<TipoInterrupcion, Integer> atendidas = new EnumMap<>(TipoInterrupcion.class);
    private final Map<TipoInterrupcion, Integer> levantadas = new EnumMap<>(TipoInterrupcion.class);

    /** Línea IRQ de una interrupción de hardware: vector − 0x20. */
    public static int irq(TipoInterrupcion t) {
        exigirHardware(t, "no tiene línea IRQ");
        return t.vector - 0x20;
    }

    /** Indica si la interrupción es síncrona (excepciones y llamadas al sistema). */
    public static boolean esSincrona(TipoInterrupcion t) { return t.clase != TipoInterrupcion.Clase.HARDWARE; }

    /** Un dispositivo levanta su línea. Cada levantamiento se cuenta aunque el bit ya estuviera pendiente. */
    public void levantar(TipoInterrupcion t) {
        exigirHardware(t, "es síncrona y la atiende la CPU directamente, no el PIC");
        irr.add(t);
        levantadas.merge(t, 1, Integer::sum);
    }

    public void enmascarar(TipoInterrupcion t) { exigirHardware(t, "no se puede enmascarar"); imr.add(t); }
    public void desenmascarar(TipoInterrupcion t) { imr.remove(t); }

    /**
     * Interrupción que se entregaría ahora: la pendiente no enmascarada de mayor prioridad, si supera a la
     * que está en servicio.
     */
    public Optional<TipoInterrupcion> siguiente() {
        Optional<TipoInterrupcion> candidata = irr.stream().filter(t -> !imr.contains(t)).min(POR_PRIORIDAD);
        TipoInterrupcion enServicio = isr.peek();
        if (enServicio != null && candidata.isPresent() && irq(candidata.get()) >= irq(enServicio)) return Optional.empty();
        return candidata;
    }

    /**
     * Reconocimiento (INTA): la interrupción pasa del IRR al ISR y se devuelve para buscar su vector en la
     * IVT.
     */
    public Optional<TipoInterrupcion> reconocer() {
        Optional<TipoInterrupcion> t = siguiente();
        t.ifPresent(i -> {
            irr.remove(i);
            isr.push(i);
            atendidas.merge(i, 1, Integer::sum);
        });
        return t;
    }

    /** Fin de interrupción (EOI): libera la interrupción en servicio de mayor prioridad. */
    public TipoInterrupcion finDeInterrupcion() {
        if (isr.isEmpty()) throw new EventoInvalidoException("EOI sin ninguna interrupción en servicio");
        return isr.pop();
    }

    public boolean pendiente(TipoInterrupcion t) { return irr.contains(t); }
    public boolean enmascarada(TipoInterrupcion t) { return imr.contains(t); }
    public Optional<TipoInterrupcion> enServicio() { return Optional.ofNullable(isr.peek()); }
    public int anidamiento() { return isr.size(); }
    public int atendidas(TipoInterrupcion t) { return atendidas.getOrDefault(t, 0); }
    public int levantadas(TipoInterrupcion t) { return levantadas.getOrDefault(t, 0); }

    /** Interrupciones pendientes (IRR), de mayor a menor prioridad. */
    public List<TipoInterrupcion> pendientes() { return irr.stream().sorted(POR_PRIORIDAD).toList(); }
    /** Líneas enmascaradas (IMR), por número de IRQ. */
    public List<TipoInterrupcion> enmascaradas() { return imr.stream().sorted(POR_PRIORIDAD).toList(); }
    /** Interrupciones en servicio (ISR), desde la más reciente. */
    public List<TipoInterrupcion> pilaEnServicio() { return List.copyOf(isr); }
    /** Cantidad de veces que se atendió cada interrupción. */
    public Map<TipoInterrupcion, Integer> atendidas() { return Map.copyOf(atendidas); }
    /** Cantidad de veces que se levantó cada línea. */
    public Map<TipoInterrupcion, Integer> levantadas() { return Map.copyOf(levantadas); }

    private static void exigirHardware(TipoInterrupcion t, String motivo) {
        if (esSincrona(t)) throw new EventoInvalidoException(t + " (0x" + Integer.toHexString(t.vector) + ") " + motivo);
    }
}
