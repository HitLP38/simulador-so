package pe.uni.so.procesos;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import pe.uni.so.aleatorio.Ecuaciones;
import pe.uni.so.aleatorio.Lcg;
import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Módulo de errores (ecuación 7): en cada bloque de {@value Ecuaciones#BLOQUE_ERRORES} procesos falla
 * exactamente uno (0,5 %), en la posición 200k + ⌊200U⌋, en la instrucción 1 + ⌊U(b − 1)⌋ y con el código
 * E01, E02 o E03 según U.
 * Cada bloque usa su propia secuencia del LCG derivada de la semilla y del número de bloque, por lo que el
 * resultado depende solo de la posición del proceso y no de la política.
 * Requisito: P9, P10.
 */
public final class ModuloErrores {

    /** Fallo planificado: instrucción en la que ocurre la excepción y su código. */
    public record Fallo(int instruccion, CodigoError codigo) {}

    /** Sorteo de un bloque: posición del proceso con error y valores U de su instante y su código. */
    private record Sorteo(int posicion, double uInstante, double uCodigo) {}

    private final long semilla;
    private final Map<Integer, Sorteo> bloques = new HashMap<>();

    public ModuloErrores(long semilla) {
        if (semilla < 0) throw new ParametroInvalidoException("La semilla debe ser ≥ 0 (" + semilla + ")");
        this.semilla = semilla;
    }

    /** Indica si el proceso en la posición dada es el que falla en su bloque. */
    public boolean errado(int posicion) {
        if (posicion < 0) throw new ParametroInvalidoException("La posición en el acumulado debe ser ≥ 0 (" + posicion + ")");
        return sorteo(posicion / Ecuaciones.BLOQUE_ERRORES).posicion == posicion;
    }

    /** Fallo del proceso en la posición dada con ráfaga {@code burst}, si corresponde. */
    public Optional<Fallo> fallo(int posicion, int burst) {
        if (!errado(posicion)) return Optional.empty();
        if (burst < 1) throw new ParametroInvalidoException("La ráfaga debe ser ≥ 1 (" + burst + ")");
        Sorteo s = sorteo(posicion / Ecuaciones.BLOQUE_ERRORES);
        return Optional.of(new Fallo(Ecuaciones.instanteFallo(burst, s.uInstante), CodigoError.conU(s.uCodigo)));
    }

    /** Fallo de un proceso según su PID (posición = PID − 1). */
    public Optional<Fallo> fallo(Pcb p) {
        return p.pid < 1 ? Optional.empty() : fallo(p.pid - 1, p.burst);
    }

    /** Posición del proceso con error del bloque k. */
    public int posicionErrado(int k) { return sorteo(k).posicion; }

    /**
     * Semilla del bloque k: SplitMix64 sobre la semilla de la máquina y k, para que bloques vecinos no
     * produzcan secuencias parecidas.
     */
    static long mezclar(long semilla, int k) {
        long z = semilla + 0x9E3779B97F4A7C15L * (k + 1L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return (z ^ (z >>> 31)) >>> 32;                                  // 32 bits: estado del LCG
    }

    private Sorteo sorteo(int k) {
        return bloques.computeIfAbsent(k, b -> {
            Lcg rng = new Lcg(mezclar(semilla, b));                     // secuencia propia por bloque
            return new Sorteo(Ecuaciones.posicionErrado(b, rng.uniforme()), rng.uniforme(), rng.uniforme());
        });
    }
}
