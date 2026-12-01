package pe.uni.so.comparador;

/**
 * Resultado de una corrida del comparador. Los promedios de tiempo se toman sobre los procesos terminados y
 * los de memoria, sobre los ticks.
 * Requisito: P17, M8.
 * @param serie aspecto que se compara: planificación o memoria
 * @param politica política de planificación usada
 * @param estrategia estrategia de asignación de memoria usada
 * @param procesos procesos de la carga
 * @param terminados procesos terminados, normalmente o por error
 * @param conError procesos abortados por una excepción
 * @param tFinal instante en que terminó o se detuvo la corrida
 * @param esperaMedia tiempo medio en la cola de listos
 * @param respuestaMedia tiempo medio de respuesta (primera CPU − llegada)
 * @param retornoMedio tiempo medio de retorno (fin − llegada)
 * @param usoCpu porcentaje de ticks con un proceso en CPU
 * @param throughput procesos terminados por cada 100 ticks
 * @param cambiosContexto cantidad de despachos
 * @param expropiaciones desalojos por la llegada de un proceso con más derecho
 * @param finesQuantum fines de quantum (Round Robin)
 * @param comparaciones huecos revisados al asignar memoria
 * @param fragExternaMedia marcos libres fuera del hueco mayor, promedio por tick
 * @param fragExternaMaxima peor fragmentación externa
 * @param fragInternaMediaKib desperdicio dentro de las páginas asignadas, promedio por tick (KiB)
 * @param esperaronMemoria procesos que esperaron al menos un tick por falta de memoria
 * @param esperaMemoriaMedia ticks medios de espera por memoria
 * @param fallosPagina fallos de página producidos por la DMA bajo demanda
 * @param milisegundos duración real de la corrida
 * @param nota vacía si terminó bien; si no, el motivo de la detención
 */
public record Resultado(Serie serie, String politica, String estrategia, int procesos, int terminados, int conError, int tFinal,
                        double esperaMedia, double respuestaMedia, double retornoMedio, double usoCpu, double throughput,
                        int cambiosContexto, int expropiaciones, int finesQuantum, long comparaciones, double fragExternaMedia,
                        int fragExternaMaxima, double fragInternaMediaKib, int esperaronMemoria, double esperaMemoriaMedia,
                        int fallosPagina, long milisegundos, String nota) {

    /** Aspecto que varía en la fila. */
    public enum Serie {
        PLANIFICACION("Planificación"), MEMORIA("Memoria");

        public final String etiqueta;

        Serie(String etiqueta) { this.etiqueta = etiqueta; }

        @Override public String toString() { return etiqueta; }
    }

    /** Indica si terminaron todos los procesos. */
    public boolean completa() { return nota.isEmpty() && terminados == procesos; }

    /** Nombre corto de la configuración, según su serie. */
    public String configuracion() { return serie == Serie.PLANIFICACION ? politica : estrategia; }
}
