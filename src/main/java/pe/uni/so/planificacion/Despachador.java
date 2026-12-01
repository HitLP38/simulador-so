package pe.uni.so.planificacion;

import java.util.ArrayList;
import java.util.List;
import pe.uni.so.excepciones.ParametroInvalidoException;
import pe.uni.so.procesos.Colas;
import pe.uni.so.procesos.Pcb;

/**
 * Despachador: entrega la CPU al proceso elegido por la política. La política decide quién ejecuta; el
 * despachador realiza el cambio de contexto sobre las colas, y su costo no cuenta como tiempo útil.
 * Requisito: P8.
 */
public class Despachador {
    private final double costo;          // ms por despacho, incluido el inicial
    private int despachos;
    private final List<String> bitacora = new ArrayList<>();

    public Despachador(double costo) {
        if (!Double.isFinite(costo) || costo < 0)
            throw new ParametroInvalidoException("Costo de despacho inválido: " + costo + " ms (debe ser finito y >= 0)");
        this.costo = costo;
    }

    /** Costo de cada cambio de contexto, en ms. */
    public double costo() { return costo; }

    /**
     * Cambio de contexto: si la CPU está ocupada, guarda el proceso saliente y lo devuelve a listos; luego
     * carga el entrante. Devuelve el instante en que el entrante empieza a ejecutar, o {@code t} si no hay a
     * quién despachar.
     */
    public double despachar(Colas colas, PoliticaPlanificacion politica, double t) {
        Pcb saliente = colas.enCpu();
        if (saliente == null && colas.listos().isEmpty()) return t;
        if (saliente != null) {
            bitacora.add("1. Guardar el contexto de " + saliente + " en su PCB (PC = " + saliente.pc() + ")");
            colas.expropiarEnCpu();
            bitacora.add("2. Pasar " + saliente + " a Listo, al final de la cola de listos");
        }
        Pcb entrante = colas.despachar(politica);
        if (entrante == null) return t;                  // solo quedan procesos suspendidos
        bitacora.add("3. " + politica.nombre() + " eligió a " + entrante + "; pasa a Ejecutando");
        bitacora.add("4. Restaurar el contexto de " + entrante + ", pasar a modo usuario y saltar a PC = " + entrante.pc());
        despachos++;
        return t + costo;
    }

    public int despachos() { return despachos; }
    public double tiempoDespacho() { return despachos * costo; }
    public List<String> bitacora() { return List.copyOf(bitacora); }

    /** Fracción útil = tiempo útil / (tiempo útil + tiempo de despacho). */
    public double fraccionUtil(double tiempoUtil) {
        return tiempoUtil / (tiempoUtil + tiempoDespacho());
    }

    /** Fracción útil en régimen de ciclos q + c: q / (q + c). */
    public static double fraccionUtilCiclo(double quantum, double costo) {
        return quantum / (quantum + costo);
    }

    /** Menor quantum que mantiene el sobrecosto c / (q + c) bajo el máximo indicado. */
    public static double quantumMinimo(double costo, double sobrecostoMaximo) {
        return costo * (1 - sobrecostoMaximo) / sobrecostoMaximo;
    }
}
