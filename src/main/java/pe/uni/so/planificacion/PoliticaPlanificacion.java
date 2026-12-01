package pe.uni.so.planificacion;

import java.util.List;
import pe.uni.so.procesos.Pcb;

/**
 * Política de planificación de corto plazo (patrón Strategy): cada política es intercambiable sin modificar
 * el Kernel.
 * Requisito: P5, P7.
 */
public interface PoliticaPlanificacion {
    String nombre();

    /** Elige, sin quitarlo, el siguiente proceso de la cola de listos. */
    Pcb elegir(List<Pcb> listos);

    /** Indica si el candidato quita la CPU al proceso actual (momentos b, c y d). */
    default boolean expropia(Pcb candidato, Pcb actual) { return false; }

    /** Quantum en unidades de tiempo; sin límite salvo en Round Robin. */
    default int quantum() { return Integer.MAX_VALUE; }
}
